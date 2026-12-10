package sturdy.language.bytecode.concrete

import org.opalj.br.*
import org.opalj.br.analyses.Project
import org.opalj.br.instructions.Instruction
import sturdy.data.{*, given}
import sturdy.effect.allocation.{Allocator, CAllocatorIntIncrement}
import sturdy.effect.callframe.ConcreteCallFrame
import sturdy.effect.except.{ConcreteExcept, ConcreteSturdyException, Except}
import sturdy.effect.failure.{ConcreteFailure, Failure}
import sturdy.effect.operandstack.ConcreteOperandStack
import sturdy.effect.store.{CStore, Store}
import sturdy.effect.symboltable.ConcreteSymbolTable
import sturdy.fix
import sturdy.fix.ConcreteFixpoint
import sturdy.language.bytecode.abstractions.*
import sturdy.language.bytecode.algorithms.java6.{resolveField, resolveMethod, selectMethodForInvocation}
import sturdy.language.bytecode.concrete.ConcreteInterpreter as ConcreteObjectOps
import sturdy.language.bytecode.generic.*
import sturdy.language.bytecode.util.ClassTypeValues
import sturdy.language.bytecode.Interpreter
import sturdy.values.arrays.*
import sturdy.values.booleans.ConcreteBooleanBranching
import sturdy.values.config
import sturdy.values.convert.&&
import sturdy.values.exceptions.ConcreteExceptional
import sturdy.values.floating.{ConcreteDoubleOps, ConcreteFloatOps, given}
import sturdy.values.integer.given
import sturdy.values.objects.*
import sturdy.values.ordering.EqOps

import java.net.URL
import scala.annotation.tailrec

object ConcreteInterpreter extends Interpreter:
  override type J[A] = NoJoin[A]
  override type I8 = Byte
  override type I16 = Short
  override type U16 = Char
  override type I32 = Int
  override type I64 = Long
  override type F32 = Float
  override type F64 = Double
  override type Bool = Boolean

  override type Addr = (Site, Int)

  override type Mth = Method
  override type StaticMth = StaticMethodDeclaration
  override type ObjType = ClassFile
  override type TypeRep = ReferenceType
  override type FieldName = FieldIdent
  override type AType = ArrayType

  enum RefValue:
    case Object(oid: Addr, cls: ClassFile, fields: Map[FieldName, Addr])
    case Array(aid: Addr, vals: Seq[Addr], arrayType: AType, arraySize: Int)
    case Null

  override type ExcV = JvmExcept[Value]


  override def topI32: Int = throw UnsupportedOperationException()

  override def topI64: Long = throw UnsupportedOperationException()

  override def topF32: Float = throw UnsupportedOperationException()

  override def topF64: Double = throw UnsupportedOperationException()

  override def topRef: RefValue = throw UnsupportedOperationException()

  override def asBoolean(v: Value)(using Failure): Boolean = v.asInt32 != 0

  override def boolean(b: Boolean): Value =
    if b then
      Value.Int32(1)
    else
      Value.Int32(0)

  given ConcreteTypeOps(using project: Project[URL]): TypeOps[RefValue, TypeRep] with
    // null is currently not supported since java lacks a bottom type we could use here
    override def typeOf(v: RefValue): ReferenceType = v match
      case RefValue.Object(_, cls, _) => cls.thisType
      case RefValue.Array(_, _, arrayType, _) => arrayType
      case RefValue.Null => throw IllegalArgumentException("can't get type of null")

    override def ifInstanceOf[A](v: RefValue, target: ReferenceType)(ifTrue: => A)(ifFalse: => A): A = v match
      // the class files of proxies (ConcreteProxies) are not part of the project
      case RefValue.Object(_, cf, _) if target.isClassType && project.classFile(cf.thisType).isEmpty =>
        if sturdy.language.bytecode.algorithms.java6.isSubtypeOf(cf, target) then ifTrue else ifFalse
      case RefValue.Object(_, cf, _) =>
        if checkInstanceOf(cf.thisType, target)(using project.classHierarchy) then ifTrue else ifFalse
      case RefValue.Array(_, _, ty, _) =>
        if checkInstanceOf(ty, target)(using project.classHierarchy) then ifTrue else ifFalse
      case RefValue.Null =>
        ifTrue

    @tailrec
    private def checkInstanceOf(objRef: ReferenceType, t: ReferenceType)(using ClassHierarchy): Boolean = objRef match
      case c: ClassType =>
        // an object is never an instance of an array type
        t.isClassType && c.isSubtypeOf(t.asClassType)
      case ArrayType(sc) => t match
        case t: ClassType =>
          Set(ClassType.Object, ClassType.Cloneable, ClassType.Serializable).contains(t)
        case t: ArrayType =>
          val tc = t.componentType
          // arrays of primitives are not arrays of objects
          tc == sc || (tc == ClassType.Object && sc.isReferenceType) || (sc match
            case sc: ClassType => tc.isClassType && sc.isSubtypeOf(tc.asClassType)
            case sc: ArrayType => tc.isReferenceType && checkInstanceOf(sc, tc.asReferenceType)
            case _: BaseType => false
            )
      case x: ArrayType => throw UnsupportedOperationException(s"ArrayType deconstruction failed unexpectedly with value $x")

  given ConcreteObjectOps
  (using alloc: Allocator[Addr, Site], store: Store[Addr, Value, NoJoin], project: Project[URL], failure: Failure, throwClass: ThrowClass): ObjectOps[FieldName, Addr, Value, ClassFile, RefValue, Site, Mth, StaticMth, I32, InvokeContext, FieldAccessContext, NoJoin] with
    override def makeObject(oid: Addr, c: ClassFile, fields: Seq[(Value, Site, FieldName)]): RefValue =
      val fieldAddrs = fields.map { (v, site, name) =>
        val addr = alloc(site)
        store.write(addr, v)
        (name, addr)
      }.toMap
      RefValue.Object(oid, c, fieldAddrs)

    override def getField(context: FieldAccessContext)(obj: RefValue, identifier: FieldName): Value = obj match
      case RefValue.Object(_, _, fields) =>
        val resolvedField = resolveField(identifier, context._2.thisType)(using throwClass(context._1))
        val addr = fields.getOrElse(resolvedField.getIdent, failure.fail(BytecodeFailure.FieldNotFound, s"field $identifier not found"))
        store.read(addr).getOrElse(failure.fail(BytecodeFailure.UnboundField, s"$identifier not bound"))
      case RefValue.Null =>
        throwClass(context._1)(ClassType.NullPointerException)
      case RefValue.Array(_, _, _, _) =>
        throwClass(context._1)(ClassTypeValues.LinkageError)

    override def setField(context: FieldAccessContext)(obj: RefValue, identifier: FieldName, v: Value): JOptionC[Unit] = obj match
      case RefValue.Object(_, _, fields) =>
        val resolvedField = resolveField(identifier, context._2.thisType)(using throwClass(context._1))
        if !fields.contains(resolvedField.getIdent) then
          JOptionC.none
        else
          store.write(fields(resolvedField.getIdent), v)
          JOptionC.some(())
      case RefValue.Null => throwClass(context._1)(ClassType.NullPointerException)
      case RefValue.Array(_, _, _, _) =>
        throw IllegalStateException(s"attempted to set field of array $obj") // vm spec doesn't cover this case

    override def invokeMethod(context: InvokeContext)(staticMethod: StaticMth, obj: RefValue, args: Seq[Value])(invoke: (RefValue, Mth, Seq[Value]) => Value): Value = obj match
      case RefValue.Null => throwClass(context._1)(ClassType.NullPointerException)
      case RefValue.Object(_, cf, _) =>
        invoke(obj, selectMethodForInvocation(context._2, staticMethod, cf, context._3)(using throwClass(context._1)), args)

      // arrays only have the methods of java.lang.Object (JLS §10.7), most importantly clone and getClass
      case RefValue.Array(_, _, _, _) =>
        val resolvedMethod = resolveMethod(staticMethod.copy(declaringClass = ClassType.Object), context._3.thisType)(using throwClass(context._1))
        if resolvedMethod.isStatic then
          throwClass(context._1)(ClassTypeValues.IncompatibleClassChangeError)
        invoke(obj, resolvedMethod, args)

    override def makeNull(): RefValue = RefValue.Null

    override def isNull(obj: RefValue): I32 = obj match
      case RefValue.Null => 1
      case _ => 0

  given ConcreteArrayOps
  (using alloc: Allocator[Addr, Site], store: Store[Addr, Value, NoJoin], project: Project[URL], f: Failure, throwClass: ThrowClass): ArrayOps[Addr, Int, Value, RefValue, AType, ArrayOpContext, NoJoin] with
    override def makeArray(ctx: ArrayOpContext)(aid: Addr, defaultValue: => Value, arrayType: AType, arraySize: Int): RefValue =
      val values = Range.Int(0, arraySize, 1).map: index =>
        val addr = alloc(Site.ArrayElementInitialization(ctx, index))
        store.write(addr, defaultValue)
        addr
      RefValue.Array(aid, values, arrayType, arraySize)

    override def get(ctx: ArrayOpContext)(array: RefValue, idx: Int): JOption[NoJoin, Value] = array match
      case RefValue.Array(_, vals, _, _) =>
        if idx >= vals.size || idx < 0 then
          JOptionC.none
        else
          store.read(vals(idx))
      case RefValue.Null =>
        throwClass(ctx)(ClassType.NullPointerException)
      case _ =>
        throw UnsupportedOperationException(s"attempted array operations on $array")

    // returns some if setting the value was successful, none otherwise
    // it can only fail by being out of bounds
    override def set(ctx: ArrayOpContext)(array: RefValue, idx: Int, v: Value): JOptionC[Unit] = array match
      case RefValue.Array(_, vals, arrayType, _) =>
        if idx >= vals.size || idx < 0 then
          JOptionC.none
        else
          // reference types need to be checked, null should pass the type check so no need for special handling
          if arrayType.componentType.isReferenceType then
            val cType = arrayType.componentType.asReferenceType
            ConcreteTypeOps(using project).ifInstanceOf(v.asRef, cType) {} {
              throwClass(ctx)(ClassType.ArrayStoreException)
            }

          store.write(vals(idx), v)
          JOptionC.some(())
      case RefValue.Null =>
        throwClass(ctx)(ClassType.NullPointerException)
      case _ =>
        throw UnsupportedOperationException(s"attempted array operations on $array")

    override def length(ctx: ArrayOpContext)(array: RefValue): Int = array match
      case RefValue.Array(_, _, _, size) =>
        size
      case RefValue.Null => throwClass(ctx)(ClassType.NullPointerException)
      case _ =>
        throw UnsupportedOperationException(s"attempted array operations on $array")

  given RefEqOps[AID, OID, ASize]: EqOps[RefValue, Boolean] with
    override def equ(v1: RefValue, v2: RefValue): Boolean = (v1, v2) match
      case (RefValue.Object(oid1, _, _), RefValue.Object(oid2, _, _)) =>
        oid1 == oid2
      case (RefValue.Array(aid1, _, _, _), RefValue.Array(aid2, _, _, _)) =>
        aid1 == aid2
      case (RefValue.Null, RefValue.Null) =>
        true
      // each remaining case (comparing anything to null or objects to arrays) must be false
      case _ =>
        false

    override def neq(v1: RefValue, v2: RefValue): Boolean =
      !this.equ(v1, v2)

  class Instance(proj: Project[URL], initStore: Map[Addr, Value]) extends GenericInstance:
    // output written to System.out and System.err by the interpreted program
    val stdout: StringBuilder = StringBuilder()
    val stderr: StringBuilder = StringBuilder()
    // whether output of the interpreted program should also be printed to the console
    var echoOutput: Boolean = false
    // system properties of the program in addition to the ones copied from the host (ConcreteJDKModels), e.g. the
    // -D options of its command line; set before the program runs
    val extraSystemProperties: scala.collection.mutable.Map[String, String] = scala.collection.mutable.LinkedHashMap()
    // the file system of the program (ConcreteFileSystemRoot): the program reads and writes the files in the directory
    // fileSystemRoot of the host (None: a new temporary directory, deleted when the JVM exits), its working directory
    // (the system property user.dir) is workingDirectory in the root, and it reads the directories
    // readOnlyHostDirectories of the host at their own paths; set before the program runs
    var fileSystemRoot: Option[java.nio.file.Path] = None
    var workingDirectory: String = "/"
    val readOnlyHostDirectories: scala.collection.mutable.Buffer[java.nio.file.Path] =
      scala.collection.mutable.ListBuffer(java.nio.file.Paths.get(System.getProperty("java.home")))

    val newFrameData: FrameData = 0
    val args: List[Value] = List()

    override val joinUnit: MayJoin.NoJoin[Unit] = implicitly
    override val jvV: MayJoin.NoJoin[Value] = implicitly
    override val joinAddr: MayJoin.NoJoin[Addr] = implicitly

    override val stack: ConcreteOperandStack[Value] = ConcreteOperandStack[Value]
    override implicit val failure: ConcreteFailure = ConcreteFailure()
    override val frame: ConcreteCallFrame[FrameData, Int, Value, Site] = ConcreteCallFrame[FrameData, Int, Value, Site](newFrameData, args.view.zipWithIndex.map((x, y) => (y, x)))
    override val except: Except[JvmExcept[Value], JvmExcept[Value], MayJoin.NoJoin] = ConcreteExcept[JvmExcept[Value]]
    override val objAlloc: Allocator[Addr, Site] = CAllocatorIntIncrement[Site]
    override val objFieldAlloc: CAllocatorIntIncrement[Site] = CAllocatorIntIncrement[Site]
    override val arrayAlloc: CAllocatorIntIncrement[Site] = CAllocatorIntIncrement[Site]
    override val arrayValAlloc: CAllocatorIntIncrement[Site] = CAllocatorIntIncrement[Site]
    override val staticAlloc: CAllocatorIntIncrement[Site] = CAllocatorIntIncrement[Site]
    override val store: CStore[Addr, Value] = CStore(initStore)

    override type InitState = InitializationResult
    override def initState(result: InitializationResult): InitState = result
    override def ifInitializationFailed(state: InitState)(failed: => Unit)(using Site): Unit =
      if state == InitializationResult.Failure then failed
    override val classInitializationState: ConcreteSymbolTable[Unit, ClassType, InitState] = ConcreteSymbolTable()
    override val staticFieldTable: ConcreteSymbolTable[Unit, FieldName, Addr] = ConcreteSymbolTable()

    override implicit val project: Project[URL] = proj

    // jvm floating point remainder is different from IEEE754 remainder, the current standard implementation of the concrete float ops
    // delegate the calculation to the jvm this code is running on
    given JvmFloatOps: ConcreteFloatOps with
      override def remainder(dividend: Float, divisor: Float): Float = dividend % divisor

    given JvmDoubleOps: ConcreteDoubleOps with
      override def remainder(dividend: Double, divisor: Double): Double = dividend % divisor

    override val bytecodeOps: BytecodeOps[Value, TypeRep] = implicitly

    override val objectOps: ObjectOps[FieldName, Addr, Value, ObjType, Value, Site, Mth, StaticMth, Value, InvokeContext, FieldAccessContext, MayJoin.NoJoin] =
      LiftedObjectOps[FieldName, Addr, Value, ObjType, Value, Site, Mth, StaticMth, Value, InvokeContext, FieldAccessContext, MayJoin.NoJoin, RefValue, I32](_.asRef, Value.ReferenceValue.apply, _.asInt32, Value.Int32.apply)(
        using ConcreteObjectOps(using objFieldAlloc, store, project, failure, this.throwClass)
      )
    override val arrayOps: ArrayOps[Addr, Value, Value, Value, AType, ArrayOpContext, MayJoin.NoJoin] =
      LiftedArrayOps[Addr, Value, Value, Value, AType, ArrayOpContext, MayJoin.NoJoin, RefValue, I32](_.asRef, Value.ReferenceValue.apply, _.asInt32, Value.Int32.apply)(
        using ConcreteArrayOps(using arrayValAlloc, store, project, failure, this.throwClass)
      )

    override val fixpoint: ConcreteFixpoint[FixIn, FixOut] = ConcreteFixpoint[FixIn, FixOut]

    // the concrete interpreter does not need a fixpoint for jumps. instead of entering the jump target recursively
    // (which consumes stack space for every loop iteration), jumps are executed in a loop.
    override def enterMethod(startPC: Int, mth: Method)(using Fixed): Unit =
      var next = startPC
      while next >= 0 do
        val pc = next
        next = -1
        except.tryCatch {
          runBody(pc, mth)
        } {
          case JvmExcept.Jump(targetPC, state) =>
            if Thread.interrupted() then throw InterruptedException("interpreter interrupted")
            restoreExceptionState(state)
            next = targetPC
          case exc => handleExcept(mth, exc)(next = _)
        }

    override def exceptionHandler(mth: Method)(using Fixed): JvmExcept[ConcreteInterpreter.Value] => Unit = exc =>
      handleExcept(mth, exc)(enterMethod(_, mth))

    private def handleExcept(mth: Method, exc: JvmExcept[Value])(continueAt: Int => Unit): Unit = exc match
      case JvmExcept.Jump(targetPC, state) =>
        restoreExceptionState(state)
        continueAt(targetPC)
      case JvmExcept.Ret(_) =>
        throw UnsupportedOperationException("unsupported instruction: ret")
      case JvmExcept.Return(_, state) =>
        restoreExceptionState(state)
      case JvmExcept.ThrowObject(exception, pc, state) =>
        restoreExceptionState(state)
        // the first handler in the exception table that covers the pc and matches the exception's class (JVM spec §2.10)
        val handler = activeExceptionHandlers(mth, pc).find: h =>
          h.catchType.forall(catchType => bytecodeOps.typeOps.ifInstanceOf(exception, catchType)(true)(false))
        // the operand stack is cleared both when the exception is caught and when the frame is left
        stack.clearCurrentOperandFrame()
        handler match
          case Some(h) =>
            stack.push(exception)
            continueAt(h.handlerPC)
          case None =>
            throwObject(exception, pc)

    // the methods currently being executed (innermost first)
    val callStack: scala.collection.mutable.Stack[Method] = scala.collection.mutable.Stack()
    // the sites of the calls of the methods of callStack (the instruction of the caller that called the method), for
    // the frames of the stack walker (ConcreteJDKModels.abstractStackWalkerCallStackWalk)
    val callSites: scala.collection.mutable.Stack[Site] = scala.collection.mutable.Stack()
    // the call stack at the point where the interpreter failed (not set for exceptions of the interpreted program)
    var failureCallStack: List[Method] = List()

    override def invoke(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Value =
      // allows stopping the interpreter, e.g., on timeouts
      if Thread.interrupted() then throw InterruptedException("interpreter interrupted")
      callStack.push(mth)
      callSites.push(site)
      // a synchronized method holds the monitor of the receiver or of its class while it runs
      val monitor = Option.when(mth.isSynchronized)(if mth.isStatic then classObject(mth.classFile.thisType) else args.head)
      monitor.foreach(monitorEntered)
      try super.invoke(mth, args)
      catch
        case e: ConcreteSturdyException[?] => throw e
        case e: Throwable =>
          if failureCallStack.isEmpty then failureCallStack = callStack.toList
          throw e
      finally
        callStack.pop()
        callSites.pop()
        monitor.foreach(monitorExited)

    // the number of times that the thread entered the monitors that it holds, by the address of the object
    private val heldMonitors = scala.collection.mutable.Map[Addr, Int]()

    private def monitorAddr(obj: Value): Option[Addr] = obj.asRef(using failure) match
      case RefValue.Object(oid, _, _) => Some(oid)
      case RefValue.Array(aid, _, _, _) => Some(aid)
      case RefValue.Null => None

    override protected def monitorEntered(obj: Value): Unit =
      monitorAddr(obj).foreach(a => heldMonitors(a) = heldMonitors.getOrElse(a, 0) + 1)

    override protected def monitorExited(obj: Value): Unit =
      monitorAddr(obj).foreach: a =>
        heldMonitors.getOrElse(a, 0) match
          case n if n <= 1 => heldMonitors.remove(a)
          case n => heldMonitors(a) = n - 1

    def holdsMonitor(obj: Value): Boolean = monitorAddr(obj).exists(heldMonitors.contains)

    // models of native methods and of JDK methods that rely on VM initialization
    lazy val jdkModels: ConcreteJDKModels = ConcreteJDKModels(this)

    override def invokeModel(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Option[Value] =
      jdkModels.invoke(mth, args)

    override protected def classInitialized(classType: ClassType)(using Fixed, Site): Unit =
      jdkModels.classInitialized(classType)

    override protected def requiresInitialization(classType: ClassType): Boolean =
      !jdkModels.modeledClasses.contains(classType.fqn)

    // the instances of proxy classes, which are not part of the project
    override def createObject(classType: ClassType)(using site: Site): Value =
      jdkModels.proxies.classFile(classType) match
        case Some(cf) => jdkModels.proxies.createInstance(cf)
        case None => super.createObject(classType)

    // the classes of proxies and lambdas, which are not part of the project
    override def getClassFile(classType: ClassType)(using Site): ClassFile =
      jdkModels.syntheticClassFile(classType).getOrElse(super.getClassFile(classType))

    override protected def staticFieldOfUninitializedClass(field: Field)(using Site): Value =
      jdkModels.staticFieldOfModeledClass(field).getOrElse(super.staticFieldOfUninitializedClass(field))

    // class objects are unique per type
    private val classObjects = scala.collection.mutable.Map[Type, Value]()
    private val classObjectTypes = scala.collection.mutable.Map[Addr, Type]()

    // all classes are defined by the boot loader (their class loader is null) and are members of its unnamed module
    // (a Module without name, loader and descriptor, as Module(ClassLoader) creates it), since the module system is
    // not initialized
    private val ModuleClass = ClassType("java/lang/Module")
    private var bootUnnamedModule: Option[Value] = None
    private def unnamedModule(using Site): Value = bootUnnamedModule.getOrElse:
      val m = createObject(ModuleClass)
      bootUnnamedModule = Some(m)
      m

    override protected def checkInterfaceSpecialReceiver(obj: Value, callingInterface: ClassFile)(using site: Site): Unit =
      obj.asRef(using failure) match
        case RefValue.Object(_, cf, _) if !project.classHierarchy.isSubtypeOf(cf.thisType, callingInterface.thisType) =>
          throwClassWithMessage(ClassType("java/lang/IllegalAccessError"),
            s"Receiver class ${cf.thisType.toJava} must be the current class or a subtype of interface ${callingInterface.thisType.toJava}")
        case _ => ()

    override def classObject(t: Type)(using site: Site): Value =
      classObjects.get(t) match
        case Some(obj) => obj
        case None =>
          val componentObj = t match
            case at: ArrayType => Some(classObject(at.componentType))
            case _ => None
          val obj = createObject(ClassType.Class)
          val classCF = getClassFile(ClassType.Class)
          componentObj.foreach(objectOps.setField(site, classCF)(obj, FieldIdent.ClassComponentType, _))
          objectOps.setField(site, classCF)(obj, FieldIdent(ClassType.Class, "module", ModuleClass), unnamedModule)
          classObjects += t -> obj
          obj.asRef(using failure) match
            case RefValue.Object(oid, _, _) => classObjectTypes += oid -> t
            case _ => ()
          obj

    // the type represented by the object, if it is a class object
    def classObjectType(v: Value): Option[Type] = v.asRef(using failure) match
      case RefValue.Object(oid, _, _) => classObjectTypes.get(oid)
      case _ => None

    // the type represented by a class object
    def typeOfClassObject(v: Value): Type = v.asRef(using failure) match
      case RefValue.Object(oid, _, _) =>
        classObjectTypes.getOrElse(oid, throw IllegalArgumentException(s"not a class object: $v"))
      case RefValue.Null => throwClass(Site.External)(ClassType.NullPointerException)
      case other => throw IllegalArgumentException(s"not a class object: $other")

    // constant method handles
    val methodHandles: scala.collection.mutable.Map[Addr, MethodHandle] = scala.collection.mutable.Map()

    override def methodHandleObject(handle: MethodHandle)(using site: Site): Value =
      val obj = createObject(ClassType("java/lang/invoke/MethodHandle"))
      obj.asRef(using failure) match
        case RefValue.Object(oid, _, _) => methodHandles += oid -> handle
        case _ => ()
      obj

    // records the call stacks where the JVM raised the last exceptions, for debugging
    var vmExceptionCallStacks: List[(ClassType, List[Method])] = List()

    override def createThrowable(c: ClassType, message: Option[String])(using site: Site): Value =
      vmExceptionCallStacks = ((c, callStack.toList) :: vmExceptionCallStacks).take(5)
      super.createThrowable(c, message)

    // string literals and interned strings
    val internedStrings: scala.collection.mutable.Map[String, Value] = scala.collection.mutable.Map()

    override def internString(value: String)(create: => Value): Value =
      internedStrings.getOrElseUpdate(value, create)
