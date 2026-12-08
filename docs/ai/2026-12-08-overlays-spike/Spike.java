package spike;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import java.nio.file.*;
import java.util.concurrent.*;

public class Spike {
  static WasmModule mod;
  static Instance inst(boolean aot, MemoryLimits lim, int[] counter) {
    var imports = ImportValues.builder().addFunction(new HostFunction("env", "host_get",
        com.dylibso.chicory.wasm.types.FunctionType.of(java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32), java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32)),
        (i, a) -> new long[]{a[0] * 2})).build();
    var b = Instance.builder(mod).withImportValues(imports);
    if (lim != null) b.withMemoryLimits(lim);
    if (aot) b.withMachineFactory(MachineFactoryCompiler::compile);
    return b.build();
  }
  static void time(String n, Runnable r) { long t = System.nanoTime(); r.run(); System.out.printf("%s: %d ms%n", n, (System.nanoTime() - t) / 1_000_000); }
  public static void main(String[] a) throws Exception {
    mod = Parser.parse(Files.readAllBytes(Path.of(a[0])));
    for (boolean aot : new boolean[]{false, true}) {
      String m = aot ? "AOT" : "interp";
      System.out.println("=== " + m);
      time(m + " instantiate", () -> inst(aot, null, null));
      var i = inst(aot, null, null);
      System.out.println("add(2,3)=" + i.export("add").apply(2, 3)[0]);
      System.out.println("host(21)=" + i.export("call_host").apply(21)[0]);
      time(m + " fib(32)", () -> System.out.println("fib=" + i.export("fib").apply(32)[0]));
      // memory limit
      var lim = inst(aot, new MemoryLimits(1, 4), null);
      System.out.println("grow(2)=" + lim.export("grow").apply(2)[0] + " grow(10)=" + lim.export("grow").apply(10)[0] + " (-1 = refused)");
      // infinite loop: interrupt after 500ms
      var ex = Executors.newSingleThreadExecutor();
      var sp = inst(aot, null, null);
      Future<?> f = ex.submit(() -> sp.export("spin").apply());
      try { f.get(1, TimeUnit.SECONDS); System.out.println("spin returned?!"); }
      catch (TimeoutException e) {
        f.cancel(true);
        try { f.get(3, TimeUnit.SECONDS); } catch (CancellationException ce) {}
        catch (TimeoutException e2) { System.out.println("spin: NOT interrupted after cancel(true), 3 s"); }
        Thread.sleep(2000);
        System.out.println("spin thread state after interrupt: " + (ex.shutdownNow().isEmpty() ? "?" : "?"));
        System.out.println("pool terminated within 2s: " + ex.awaitTermination(2, TimeUnit.SECONDS));
      }
    }
    System.exit(0);
  }
}
