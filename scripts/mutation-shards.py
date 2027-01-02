#!/usr/bin/env python3
"""Run PIT complet découpé en lots (TODO §108) : classes de chaque lot, puis score de l'ensemble.

Les lots sont calculés depuis l'arborescence : un paquet de premier niveau sous chaque racine de pit.targetClasses
(pom) est indivisible, les paquets sont répartis selon la taille des sources. Un nouveau paquet entre donc de lui-même
dans un lot. Le seuil pit.mutationThreshold s'applique au score de tous les lots réunis, jamais lot par lot.

Usage : scripts/mutation-shards.py targets --shard I --of N
        scripts/mutation-shards.py score <dossier> --of N [--out target/pit-reports/mutations.xml]
        scripts/mutation-shards.py --self-test
<dossier> contient pit-report-1/mutations.xml … pit-report-N/mutations.xml.
"""

import argparse
import pathlib
import re
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCES = "src/main/java"


def pom_property(repo, name):
    found = re.search(rf"<{re.escape(name)}>(.*?)</{re.escape(name)}>", (repo / "pom.xml").read_text(encoding="utf-8"))
    if not found:
        raise SystemExit(f"{name} introuvable dans pom.xml")
    return found.group(1).strip()


def units(repo):
    """(taille, motifs PIT) de chaque paquet ou classe isolée sous les racines du périmètre."""
    result = []
    for pattern in pom_property(repo, "pit.targetClasses").split(","):
        if not pattern.endswith(".*"):
            raise SystemExit(f"Motif non découpable (attendu paquet.*) : {pattern}")
        package = pattern[:-2]
        for child in sorted((repo / SOURCES / package.replace(".", "/")).iterdir()):
            if child.is_dir():
                size = sum(f.stat().st_size for f in child.rglob("*.java"))
                if size:
                    result.append((size, [f"{package}.{child.name}.*"]))
            elif child.suffix == ".java" and child.name != "package-info.java":
                fqcn = f"{package}.{child.stem}"
                result.append((child.stat().st_size, [fqcn, f"{fqcn}$*"]))
    return result


def shards(repo, count):
    """Répartition déterministe : le plus gros d'abord, dans le lot le moins chargé."""
    bins = [[0, []] for _ in range(count)]
    for size, patterns in sorted(units(repo), key=lambda unit: (-unit[0], unit[1])):
        lightest = min(bins, key=lambda b: b[0])
        lightest[0] += size
        lightest[1].extend(patterns)
    if any(not patterns for _, patterns in bins):
        raise SystemExit(f"Lot vide : moins de paquets que de lots ({count})")
    return [sorted(patterns) for _, patterns in bins]


def merge(reports, count, out):
    """Réunit les N rapports ; un rapport absent ou vide fait échouer (score partiel = faux score)."""
    merged = ET.Element("mutations")
    for index in range(1, count + 1):
        path = reports / f"pit-report-{index}" / "mutations.xml"
        try:
            mutations = list(ET.parse(path).getroot())
        except (OSError, ET.ParseError) as error:
            raise SystemExit(f"Lot {index}/{count} : rapport illisible, score non calculé ({error})")
        if not mutations:
            raise SystemExit(f"Lot {index}/{count} : aucun mutant, score non calculé")
        merged.extend(mutations)
    out.parent.mkdir(parents=True, exist_ok=True)
    ET.ElementTree(merged).write(out, encoding="utf-8", xml_declaration=True)
    detected = sum(1 for m in merged if m.get("detected") == "true")
    return detected, len(merged)


def score(repo, reports, count, out):
    threshold = int(pom_property(repo, "pit.mutationThreshold"))
    detected, total = merge(reports, count, out)
    passed = detected * 100 >= threshold * total
    print(f"Score de mutation global : {100 * detected / total:.2f} % ({detected}/{total}), seuil {threshold} % : "
          f"{'atteint' if passed else 'NON ATTEINT'}", file=sys.stderr)
    return 0 if passed else 1


def self_test():
    with tempfile.TemporaryDirectory() as tmp:
        repo = pathlib.Path(tmp)
        (repo / "pom.xml").write_text("<p><pit.targetClasses>be.x.domain.*,be.x.infra.pdf.*</pit.targetClasses>\n"
                                      "<pit.mutationThreshold>85</pit.mutationThreshold></p>", encoding="utf-8")
        for name, size in (("domain/big/A", 900), ("domain/mid/deep/B", 500), ("domain/small/C", 100),
                           ("domain/Loose", 50), ("domain/package-info", 10), ("infra/pdf/r/D", 400)):
            path = repo / SOURCES / "be/x" / f"{name}.java"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("x" * size, encoding="utf-8")
        got = shards(repo, 2)
        assert got == [["be.x.domain.big.*", "be.x.domain.small.*"],
                       ["be.x.domain.Loose", "be.x.domain.Loose$*", "be.x.domain.mid.*", "be.x.infra.pdf.r.*"]], got

        reports = repo / "reports"

        def write(index, *detected):
            folder = reports / f"pit-report-{index}"
            folder.mkdir(parents=True, exist_ok=True)
            body = "".join(f'<mutation detected="{str(d).lower()}"/>' for d in detected)
            (folder / "mutations.xml").write_text(f"<mutations>{body}</mutations>", encoding="utf-8")

        out = repo / "out" / "mutations.xml"

        def fails(count):
            try:
                score(repo, reports, count, out)
            except SystemExit:
                return True
            return False

        # Un lot à 70 % passe si l'ensemble tient le seuil ; 85 % pile passe, en dessous échoue.
        write(1, *[True] * 10)
        write(2, *[True] * 7, *[False] * 3)
        assert score(repo, reports, 2, out) == 0
        assert len(ET.parse(out).getroot()) == 20
        write(2, *[True] * 6, *[False] * 4)
        assert score(repo, reports, 2, out) == 1
        assert fails(3), "rapport absent accepté"
        write(3)
        assert fails(3), "rapport vide accepté"
    print("self-test ok", file=sys.stderr)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", nargs="?", choices=["targets", "score"])
    parser.add_argument("reports", nargs="?", type=pathlib.Path)
    parser.add_argument("--shard", type=int)
    parser.add_argument("--of", type=int)
    parser.add_argument("--out", type=pathlib.Path, default=ROOT / "target/pit-reports/mutations.xml")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    if args.command == "targets" and args.of and args.shard and 1 <= args.shard <= args.of:
        print(",".join(shards(ROOT, args.of)[args.shard - 1]))
        return 0
    if args.command == "score" and args.reports and args.of:
        return score(ROOT, args.reports, args.of, args.out)
    parser.error("arguments incomplets")


if __name__ == "__main__":
    sys.exit(main())
