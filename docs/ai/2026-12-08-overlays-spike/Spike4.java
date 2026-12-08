package spike;
import com.dylibso.chicory.runtime.*;
import com.dylibso.chicory.wasm.*;
import java.nio.file.*;
public class Spike4 { public static void main(String[] a) throws Exception {
  var mod = Parser.parse(Files.readAllBytes(Path.of(a[0])));
  try { Instance.builder(mod).build(); System.out.println("unlinked import accepted?!"); }
  catch (Throwable e) { System.out.println("unlinked import -> " + e.getClass().getSimpleName() + ": " + e.getMessage()); }
  System.out.println("imports declared: " + mod.importSection().stream().map(i -> i.module()+"."+i.name()).toList());
}}
