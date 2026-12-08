package spike;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import com.dylibso.chicory.wasm.types.*;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;

/** args: scenario(same|distinct|hash|factory) iterations wasmDir */
public class Spike5Ctl {
  static final ImportValues IMP = ImportValues.builder().addFunction(new HostFunction("env", "host_get",
      FunctionType.of(List.of(ValType.I32), List.of(ValType.I32)), (i, a) -> new long[]{0})).build();

  static byte[] withCustomSection(byte[] w, int n) {
    byte[] name = ("n" + n).getBytes();
    byte[] payload = new byte[16]; payload[0] = (byte) n; payload[1] = (byte) (n >> 8);
    int len = 1 + name.length + payload.length;
    var o = new java.io.ByteArrayOutputStream(); o.writeBytes(w); o.write(0); o.write(len); o.write(name.length); o.writeBytes(name); o.writeBytes(payload);
    return o.toByteArray();
  }
  static final List<Object> KEEP=new ArrayList<>();
  static Object once2(byte[] bytes){var mod=Parser.parse(bytes);return Instance.builder(mod).withImportValues(IMP).withMachineFactory(MachineFactoryCompiler::compile).build();}
  static long metaspaceKb() { for (var p : ManagementFactory.getMemoryPoolMXBeans()) if (p.getName().equals("Metaspace")) return p.getUsage().getUsed() / 1024; return -1; }
  static void gc() { for (int i = 0; i < 3; i++) { System.gc(); try { Thread.sleep(150); } catch (Exception e) {} } }
  static void snap(String l) {
    var cl = ManagementFactory.getClassLoadingMXBean();
    System.out.printf("%-22s loaded=%d total=%d unloaded=%d metaspace=%d KB%n", l, cl.getLoadedClassCount(), cl.getTotalLoadedClassCount(), cl.getUnloadedClassCount(), metaspaceKb());
  }
  static long once(byte[] bytes, boolean factory) {
    var mod = Parser.parse(bytes);
    var b = Instance.builder(mod).withImportValues(IMP);
    b.withMachineFactory(factory ? MachineFactoryCompiler.compile(mod) : MachineFactoryCompiler::compile);
    return b.build().export("add").apply(1, 2)[0];
  }
  public static void main(String[] a) throws Exception {
    String sc = a[0]; int n = Integer.parseInt(a[1]); Path dir = Path.of(a[2]);
    List<byte[]> v = new ArrayList<>();
    for (int k = 0; k < 8; k++) v.add(Files.readAllBytes(dir.resolve("v" + k + ".wasm")));
    gc(); snap("start"); long t0 = System.nanoTime();
    for (int i = 0; i < n; i++) {
      switch (sc) {
        case "same" -> once(v.get(0), false);
        case "distinct" -> KEEP.add(once2(v.get(i % 8)));
        case "hash" -> once(withCustomSection(v.get(i % 8), i), false);
        case "factory" -> once(v.get(i % 8), true);
      }
      if (i % 250 == 249) { snap("after " + (i + 1)); }
    }
    System.out.printf("elapsed %d ms (%.1f ms/load)%n", (System.nanoTime() - t0) / 1_000_000, (System.nanoTime() - t0) / 1e6 / n);
    snap("before GC"); gc(); snap("after GC");
    if (a.length > 3) { var h = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class); h.dumpHeap(a[3], true); System.out.println("heap dump (live) " + a[3]); }
    System.exit(0);
  }
}
