# Overlays de test

`probe/` est un overlay WASM minimal (Rust) qui sert aux tests de l'exécuteur d'overlays (TODO §163). Le binaire
`src/test/resources/overlay/probe.wasm` est versionné pour que la CI n'ait pas besoin de Rust.

Reconstruction (Rust stable, cible `wasm32-unknown-unknown`) :

    cd src/test/overlay-fixtures/probe
    cargo build --release --target wasm32-unknown-unknown
    cp target/wasm32-unknown-unknown/release/probe.wasm ../../resources/overlay/probe.wasm

`deposit/build.py` génère `src/test/resources/overlay/deposit.wasm` (sans dépendance, Python 3) : le module dépose
deux pièces (`text/note.txt` et `data.json`) puis rend `{"ok":true}`, pour la reprise des pièces de la brique BPMN
(TODO §200, D-OVERLAY-PIECES). Reconstruction :

    python -I src/test/overlay-fixtures/deposit/build.py
