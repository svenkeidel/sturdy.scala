package sturdy.language.bytecode.analyses

import org.opalj.br.*
import sturdy.language.bytecode.generic.{FileSystemModels, MethodModels}

// The natives of the file system for the constant analysis (the abstract instance of generic.FileSystemModels, which
// the concrete interpreter implements with a root directory of the host in ConcreteFileSystemModel). The analysis does
// not know the file system, so all natives have the same model, which follows from their signatures: they return an
// unknown value of their return type, write unknown bytes into the arrays they get (the buffers of read), and may throw
// the exceptions that they declare (IOException, FileNotFoundException, UnixException), a NullPointerException for
// null arguments and an IndexOutOfBoundsException for the ranges of the arrays they get. The natives do not call
// methods of the program, and they only write the fields of library objects (FileDescriptor.fd, the fields of
// UnixFileAttributes) and off-heap memory, which the analysis does not track. The analysis neither reads nor writes
// files of the host, so it does not depend on the root directory of the concrete interpreter (ConcreteFileSystemRoot),
// and the system properties of the paths (user.dir, java.io.tmpdir, ...) are unknown.
class AbstractFileSystemModel(interp: AbstractInterpreter.Instance) extends FileSystemModels[AbstractInterpreter.Value](interp.project):
  import AbstractInterpreter.*
  import interp.store


  private def model(mth: Method): Op = args => (site, _) ?=>
    val refArgs = args.drop(if mth.isStatic then 0 else 1).collect { case Value.ReferenceValue(r) => r }
    refArgs.foreach(_.arrays.foreach(a => store.write(a.elements, topOf(a.arrayType.componentType))))
    val others = Option.when(refArgs.exists(_.mayBeNull))(ClassType.NullPointerException).toSeq ++
      Option.when(mth.parameterTypes.exists(_.isArrayType))(ClassType("java/lang/IndexOutOfBoundsException"))
    Some(interp.unknownResult(mth.returnType, declaredExceptions(mth), others))

  override protected def resolve(mth: Method): Option[(String, Op)] = super.resolve(mth).map((k, _) => k -> model(mth))
