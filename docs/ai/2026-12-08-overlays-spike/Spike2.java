package spike;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import java.nio.file.*;

public class Spike2 {
  public static void main(String[] a) throws Exception {
    var mod = Parser.parse(Files.readAllBytes(Path.of(a[0])));
    for (boolean aot : new boolean[]{false, true}) {
      var b = Instance.builder(mod).withImportValues(ImportValues.builder().addFunction(new HostFunction("env","host_get",
        com.dylibso.chicory.wasm.types.FunctionType.of(java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32), java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32)), (i,x)->new long[]{0})).build());
      if (aot) b.withMachineFactory(MachineFactoryCompiler::compile);
      var inst = b.build();
      Throwable[] err = new Throwable[1];
      long[] t1 = new long[1];
      Thread t = new Thread(() -> { try { inst.export("spin").apply(); } catch (Throwable e) { err[0] = e; t1[0] = System.nanoTime(); } });
      t.start(); Thread.sleep(1000);
      long t0 = System.nanoTime(); t.interrupt(); t.join(5000);
      System.out.println((aot ? "AOT" : "interp") + " alive after 5 s: " + t.isAlive() + ", stop latency " + (t1[0]-t0)/1_000_000.0 + " ms, exception " + (err[0]==null?null:err[0].getClass().getSimpleName()));
      if (t.isAlive()) { System.out.println("-> NOT interruptible"); }
      // reuse after interrupt?
      try { System.out.println("reuse add: " + inst.export("add").apply(1,2)[0]); } catch (Throwable e) { System.out.println("reuse failed: " + e); }
    }
    System.exit(0);
  }
}
