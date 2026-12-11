import java.util.*;
import javax.tools.*;
import com.sun.source.util.JavacTask;
public final class ParseJava {
 public static void main(String[] args)throws Exception{
  JavaCompiler compiler=ToolProvider.getSystemJavaCompiler();if(compiler==null)throw new IllegalStateException("JDK required");
  DiagnosticCollector<JavaFileObject> errors=new DiagnosticCollector<>();
  try(StandardJavaFileManager manager=compiler.getStandardFileManager(errors,null,null)){
   JavacTask task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none"),null,manager.getJavaFileObjectsFromStrings(Arrays.asList(args)));
   for(var unit:task.parse()){}
   for(var d:errors.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)throw new IllegalArgumentException(d.toString());
  }
  System.out.println("PASS: Java syntax parsing (not Android SDK type checking)");
 }
}
