package spike;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import com.dylibso.chicory.wasm.types.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** args: module.wasm corpusDir memoryPages(64KiB) timeoutMs aot|interp */
public class Spike6 {
  public static void main(String[] a) throws Exception {
    byte[] wasm = Files.readAllBytes(Path.of(a[0]));
    int pages = Integer.parseInt(a[2]); int declared = Parser.parse(wasm).memorySection().orElseThrow().getMemory(0).limits().initialPages(); System.out.println("memoire declaree (pages initiales) = " + declared); long timeoutMs = Long.parseLong(a[3]); boolean aot = a[4].equals("aot");
    System.out.printf("module %d KB, memory cap %d MiB, %s%n", wasm.length / 1024, pages / 16, a[4]);
    long t0 = System.nanoTime();
    var mod = Parser.parse(wasm);
    var factory = aot ? MachineFactoryCompiler.compile(mod) : null;   // compilé une fois par module, partagé par les instances
    System.out.printf("parse%s: %d ms%n", aot ? " + compilation AOT" : "", (System.nanoTime() - t0) / 1_000_000);
    var files = new ArrayList<Path>();
    try (var s = Files.list(Path.of(a[1]))) { s.filter(p -> p.toString().endsWith(".zip")).sorted().forEach(files::add); }
    var ex = Executors.newCachedThreadPool(r -> { var t = new Thread(r); t.setDaemon(true); return t; });
    for (var f : files) {
      byte[] zip = Files.readAllBytes(f);
      Map<String, Integer> workspace = new LinkedHashMap<>();
      long[] bytesPut = {0};
      var host = new HostFunction("env", "put",
          FunctionType.of(List.of(ValType.I32, ValType.I32, ValType.I32, ValType.I32), List.of(ValType.I32)),
          (inst, args) -> {
            String name = new String(inst.memory().readBytes((int) args[0], (int) args[1]), StandardCharsets.UTF_8);
            workspace.put(name, (int) args[3]); if (name.startsWith("text/")) System.out.println("   [dépôt " + name + "] " + new String(inst.memory().readBytes((int) args[2], (int) Math.min(args[3], 90)), StandardCharsets.UTF_8).replace("\n", " | ")); bytesPut[0] += args[3];   // l'hôte revalide le nom côté dépôt
            return new long[]{0};
          });
      String verdict; long ms; int peakPages = -1;
      long s0 = System.nanoTime();
      try {
        var b = Instance.builder(mod).withImportValues(ImportValues.builder().addFunction(host).build())
            .withMemoryLimits(new MemoryLimits(declared, pages));
        if (aot) b.withMachineFactory(factory);
        var inst = b.build();
        Callable<String> job = () -> {
          int ptr = (int) inst.export("alloc").apply(zip.length)[0];
          inst.memory().write(ptr, zip);
          long packed = inst.export("process").apply(ptr, zip.length)[0];
          int rp = (int) (packed >>> 32), rl = (int) packed;
          return new String(inst.memory().readBytes(rp, rl), StandardCharsets.UTF_8);
        };
        var fut = ex.submit(job);
        try { verdict = fut.get(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (TimeoutException te) { fut.cancel(true); verdict = "TIMEOUT (interrompu)"; }
        catch (ExecutionException ee) { verdict = "TRAP " + ee.getCause().getClass().getSimpleName() + ": " + String.valueOf(ee.getCause().getMessage()).split("\n")[0]; }
        peakPages = inst.memory().pages();
      } catch (Throwable t) { verdict = "ERREUR " + t; }
      ms = (System.nanoTime() - s0) / 1_000_000;
      String shown = verdict.length() > 1500 ? verdict.substring(0, 1500) + "…" : verdict;
      System.out.printf("%-26s %5d KB in %5d ms, mem %4s MiB, put=%d (%d KB)  -> %s%n", f.getFileName(), zip.length / 1024, ms, peakPages < 0 ? "?" : String.valueOf(peakPages / 16), workspace.size(), bytesPut[0] / 1024, shown);
    }
    System.exit(0);
  }
}
