package spike;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import java.nio.file.*;

public class Spike3 {
  static ImportValues imp() { return ImportValues.builder().addFunction(new HostFunction("env","host_get",
        com.dylibso.chicory.wasm.types.FunctionType.of(java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32), java.util.List.of(com.dylibso.chicory.wasm.types.ValType.I32)), (i,x)->new long[]{0})).build(); }
  public static void main(String[] a) throws Exception {
    // 1. declared 65536 pages (4 GiB) initial memory
    byte[] big = {0,'a','s','m',1,0,0,0, 5,5, 1,0,(byte)0x80,(byte)0x80,4};
    for (boolean lim : new boolean[]{false, true}) {
      try {
        var m = Parser.parse(big);
        var b = Instance.builder(m); if (lim) b.withMemoryLimits(new MemoryLimits(1, 16));
        b.build(); System.out.println("huge memory instantiated, limits=" + lim);
      } catch (Throwable e) { System.out.println("huge memory, limits=" + lim + " -> " + e.getClass().getSimpleName() + ": " + e.getMessage()); }
    }
    // 2. deep recursion
    var mod = Parser.parse(Files.readAllBytes(Path.of(a[0])));
    for (boolean aot : new boolean[]{false, true}) {
      var b = Instance.builder(mod).withImportValues(imp()); if (aot) b.withMachineFactory(MachineFactoryCompiler::compile);
      var inst = b.build();
      for (int n : new int[]{1000, 100000, 100000000}) {
        try { System.out.println((aot?"AOT":"interp")+" deep("+n+")="+inst.export("deep").apply(n)[0]); }
        catch (Throwable e) { System.out.println((aot?"AOT":"interp")+" deep("+n+") -> "+e.getClass().getName()+": "+e.getMessage()); }
      }
    }
    // 3. garbage module
    for (byte[] g : new byte[][]{ {1,2,3}, {0,'a','s','m',1,0,0,0, 1,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,0x0f}, new byte[0]}) {
      try { Parser.parse(g); System.out.println("garbage accepted?!"); } catch (Throwable e) { System.out.println("garbage -> " + e.getClass().getSimpleName()); }
    }
    System.exit(0);
  }
}
