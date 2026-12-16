package sturdy.language.bytecode.generic

import org.opalj.bi.ACC_STATIC
import org.opalj.br.analyses.Project
import org.opalj.br.instructions.*
import org.opalj.br.*

import scala.language.implicitConversions

import sturdy.data.{JOption, JOptionC, MayJoin, NoJoin, noJoin}
import sturdy.effect.allocation.Allocator
import sturdy.effect.callframe.DecidableMutableCallFrame
import sturdy.effect.except.Except
import sturdy.effect.failure.{Failure, FailureKind}
import sturdy.effect.operandstack.DecidableOperandStack
import sturdy.effect.store.Store
import sturdy.effect.symboltable.DecidableSymbolTable
import sturdy.effect.{Effect, EffectList, EffectStack, SturdyThrowable}
import sturdy.fix
import sturdy.language.bytecode.abstractions.{ArrayOpContext, FieldAccessContext, FieldIdent, InvokeContext, InvokeType, Site, StaticMethodDeclaration, getIdent}
import sturdy.language.bytecode.algorithms.java6.{accessControl, resolveClass, resolveField, resolveInterfaceMethod, resolveMethod}
import sturdy.language.bytecode.generic.FixIn.Eval
import sturdy.language.bytecode.util.ClassTypeValues
import sturdy.values.MaybeChanged.Unchanged
import sturdy.values.arrays.ArrayOps
import sturdy.values.booleans.BooleanBranching
import sturdy.values.config.Overflow
import sturdy.values.objects.ObjectOps
import sturdy.values.{Finite, Join, MaybeChanged, Widen}

import java.net.URL
import scala.annotation.tailrec

// Jumps, returns and thrown objects are modeled as exceptions.
//
// `state` is the state of the effects of FixIn.Exception (operand stack, locals, heap, static fields) at the point
// where the exception was raised, and handlers continue in this state. The state is opaque to the generic interpreter
// (it is the state of the effect stack of the interpreter that instantiates it): an interpreter that joins two
// branches of which one throws keeps only the state of the branch that continues in its effects; an interpreter
// whose effects are stateless has the state ().
enum JvmExcept[V]:
  case Jump(pc: Int, state: Any)
  case Ret(pc: V)
  case Return(returnValue: V, state: Any)
  // the pc is the instruction of the current method that raised the exception or that invoked the method that raised it.
  // it determines the active exception handlers. it is part of the exception, since an interpreter may handle
  // exceptions only after the evaluation of the current block has finished (e.g., when it joins the branches of the block).
  case ThrowObject(exception: V, pc: Int, state: Any)

// throw an exception given its class and a site
type ThrowClass = Site => ClassType => Nothing

enum FixIn:
  case Eval(inst: Instruction, mth: Method, pc: Int)
  // the context of the invocation (see GenericInterpreter.calleeContext): empty unless the analysis is object-sensitive
  case Jump(pc: Int, mth: Method, ctx: List[Site])
  // not evaluated, only identifies the effects whose state is stored in exceptions
  case Exception

enum FixOut:
  case Eval()
  case Jump()

given Join[FixOut] with
  override def apply(v1: FixOut, v2: FixOut): MaybeChanged[FixOut] = Unchanged(v1)

given Finite[FixIn] with {}

given Finite[FixOut] with {}

// The generic interpreter of JVM bytecode: the shared interpreter of the concrete interpreter (ConcreteInterpreter)
// and the abstract interpreters (analyses.AbstractInterpreter, analyses.CFAAnalysis).
//
// Design principle (Sven Keidel, Casper Bach Poulsen, and Sebastian Erdweg. 2018. Compositional Soundness Proofs of
// Abstract Interpreters. Proc. ACM Program. Lang. 2, ICFP, Article 72. https://doi.org/10.1145/3236767): the concrete
// and the abstract interpreters share one implementation of the semantics that is parameterized by an interface of
// operations, and each interpreter instantiates the interface with its own domains. The soundness of an abstract
// interpreter then decomposes into one soundness lemma per operation of the interface (the abstract operation
// approximates the concrete one); the soundness of the shared code itself follows from parametricity, as a free
// theorem. This holds only if the shared code is independent of the analysis:
//   - the shared code only uses the operations of the interface on the values, addresses and states of the
//     interpreters (bytecodeOps, objectOps, arrayOps, the effects, and the protected and abstract members below),
//     never their representation;
//   - the interface does not leak details of an abstract domain into the shared code (Section 5 of the paper): its
//     operations do not expose types with a non-standard ordering, such as an abstract boolean with a Top element on
//     which the shared code would case-split. Instead, operations that decide take continuations (e.g., boolBranch,
//     ifInstanceOf, ifInitializationFailed), and each interpreter decides which of them to run, and how to join them;
//   - decisions of an analysis (which effects are global, where basic blocks end, how values are refined, how library
//     methods are modeled) are operations that the analysis implements, with defaults that describe the plain JVM
//     semantics. They must not be made in the shared code, e.g., with a test of the analysis or of its options.
trait GenericInterpreter[V, Addr, ObjType, ObjRep, TypeRep, ExcV, J[_] <: MayJoin[?]]:
  val fixpoint: fix.Fixpoint[FixIn, FixOut]
  type Fixed = FixIn => FixOut

  val bytecodeOps: BytecodeOps[V, ReferenceType]

  import bytecodeOps.*

  val objectOps: ObjectOps[FieldIdent, Addr, V, ClassFile, V, Site, Method, StaticMethodDeclaration, V, InvokeContext, FieldAccessContext, J]
  val arrayOps: ArrayOps[Addr, V, V, V, ArrayType, ArrayOpContext, J]

  implicit val joinUnit: J[Unit]
  implicit val jvV: J[V]
  implicit val joinAddr: J[Addr]

  implicit val failure: Failure
  implicit val except: Except[JvmExcept[V], ExcV, J]
  val stack: DecidableOperandStack[V]
  val objAlloc: Allocator[Addr, Site]
  val objFieldAlloc: Allocator[Addr, Site]
  val arrayAlloc: Allocator[Addr, Site]
  val arrayValAlloc: Allocator[Addr, Site]
  val staticAlloc: Allocator[Addr, Site]
  val store: Store[Addr, V, J]
  type FrameData = Int
  val frame: DecidableMutableCallFrame[FrameData, Int, V, Site]

  // the outcome of the initialization of a class (JVM spec §5.5)
  enum InitializationResult:
    // initialization is currently running
    case Ongoing
    // initialization was successful
    case Success
    // class is marked as erroneous
    case Failure

  // the initialization state of a class, which describes initialization results. The interpreter that instantiates the
  // generic interpreter chooses its representation: the concrete interpreter stores one result, an analysis may store
  // a description of several results (e.g., the initialization may have failed on some paths and succeeded on others).
  type InitState

  // the initialization state that describes the result
  def initState(result: InitializationResult): InitState

  // continues with failed if the initialization described by the state failed, and without an effect if it is
  // running or succeeded (a running initialization behaves like a successful one: the static initializer is not run
  // again). An analysis continues with both if the state describes both.
  def ifInitializationFailed(state: InitState)(failed: => Unit)(using Site): Unit

  // holds the initialization results of classes
  val classInitializationState: DecidableSymbolTable[Unit, ClassType, InitState]
  // holds the static fields of classes
  // may only be accessed after successful initialization
  val staticFieldTable: DecidableSymbolTable[Unit, FieldIdent, Addr]

  // The generic interpreter is independent of the analysis: which effects belong to the states of the effect stack
  // (the in- and out-states of fixpoint nodes, the states of jumps, returns and exceptions, and the joins of
  // alternative computations) is decided by the interpreter that instantiates it. By default, all of them do; an
  // analysis may keep some of them as global states instead (e.g., the global heap of AbstractInterpreter).
  protected def stateEffects(effects: Effect*): EffectList = EffectList(effects*)

  // needs to be lazy due to the initialization order, do not use the companion object here!
  // the initialization state of the classes belongs to the state, since it determines which static fields exist
  implicit val effectStack: EffectStack = new EffectStack(
    stateEffects(stack, failure, except, objFieldAlloc, objAlloc, arrayValAlloc, arrayAlloc, store, frame, staticFieldTable, classInitializationState),
    { case FixIn.Exception => exceptionEffects },
    { case FixIn.Exception => exceptionEffects })

  // the effects of the states of exceptions, built once (they are needed for every jump, return and exception); lazy
  // because stateEffects may use fields of subclasses
  private lazy val exceptionEffects: EffectList = stateEffects(stack, store, frame, staticFieldTable, classInitializationState)

  // the effects that are local to the current method invocation
  private lazy val frameEffects: EffectList = EffectList(stack, frame)

  // the state stored in exceptions (see JvmExcept)
  protected def exceptionState(): Any = effectStack.getOutState(FixIn.Exception)

  // continues in the state in which an exception was raised
  protected def restoreExceptionState(state: Any): Unit = effectStack.setOutState(FixIn.Exception, state)

  protected def jump(target: Int): Nothing =
    throwWithState(JvmExcept.Jump(target, _))

  protected def throwObject(exception: V, pc: Int): Nothing =
    throwWithState(JvmExcept.ThrowObject(exception, pc, _))

  // Throws a jump, return or exception that carries the current state of the effects of FixIn.Exception, which its
  // handler restores. The state that remains after the throw is only meaningful to interpreters that join it (with
  // the states of alternative computations and with the outputs of other iterations of fixpoint nodes); they may
  // leave it in a canonical form (leaveThrownState).
  private def throwWithState(exc: Any => JvmExcept[V]): Nothing =
    val state = exceptionState()
    leaveThrownState()
    except.throws(exc(state))

  // Called after the state of a jump, return or exception has been captured. By default, the state is kept (the
  // jumps continue in the current state).
  protected def leaveThrownState(): Unit = ()

  // evaluates body and handles the objects it throws (used by models of methods that catch exceptions, e.g.,
  // reflective invocations that wrap the exceptions of the invoked method). other control flow is propagated.
  def catchThrown[A](body: => A)(handler: V => A)(using J[A]): A =
    except.tryCatch(body) {
      case JvmExcept.ThrowObject(exc, _, state) =>
        restoreExceptionState(state)
        handler(exc)
      case e => except.throws(e)
    }

  // throws the exception object at the current instruction
  def throwValue(exception: V)(using site: Site): Nothing =
    throwObject(exception, currentPC)

  implicit val project: Project[URL]

  private def fail(k: FailureKind, what: String) = failure.fail(k, what)

  private lazy val num = GenericInterpreterNumerics[V, ReferenceType](bytecodeOps)

  // The instructions are evaluated in two methods (opcodes below 178, and from 178 on): HotSpot does not compile
  // methods with more than 8000 bytes of bytecode (-XX:+DontCompileHugeMethods, the default), and a single method
  // would be interpreted.
  def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
    if inst.opcode < 178 then evalLocal(inst, mth, pc) else evalGlobal(inst, mth, pc)

  // constants, locals, arrays, the operand stack, arithmetic, branches, switches and returns (opcodes 0 - 177)
  private def evalLocal(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
    implicit val site: Site = Site.Instruction(mth, pc)
    inst match
      // No Op opcode 0
      case NOP =>
        ()

      // push NULL on stack opcode 1
      case ACONST_NULL =>
        stack.push(objectOps.makeNull())

      // Lit Ops opcode 2 - 17
      case inst if 2 <= inst.opcode && inst.opcode <= 17 =>
        stack.push(num.evalNumericOp(inst))

      // LDC opcode 18
      case inst: LoadInt =>
        stack.push(num.evalNumericOp(inst))
      case inst: LoadFloat =>
        stack.push(num.evalNumericOp(inst))
      case LoadClass(t) =>
        stack.push(classObject(t))
      case LoadString(value) =>
        stack.push(makeStringObj(fixRecordToStringPrefix(mth, value)))
      case LoadMethodHandle(handle) =>
        stack.push(methodHandleObject(handle))
      case inst@(LoadDynamic(_, _, _) | LoadMethodType(_)) =>
        throw UnsupportedOperationException(s"unsupported instruction: $inst")

      // LDC_W opcode 19
      case inst: LoadInt_W =>
        stack.push(num.evalNumericOp(inst))
      case inst: LoadFloat_W =>
        stack.push(num.evalNumericOp(inst))
      case LoadClass_W(t) =>
        stack.push(classObject(t))
      case LoadString_W(value) =>
        stack.push(makeStringObj(fixRecordToStringPrefix(mth, value)))
      case LoadMethodHandle_W(handle) =>
        stack.push(methodHandleObject(handle))
      case inst@LoadMethodType_W(_) =>
        throw UnsupportedOperationException(s"unsupported instruction: $inst")


      // LDC2_W opcode 20
      case inst: LoadLong =>
        stack.push(num.evalNumericOp(inst))
      case inst: LoadDouble =>
        stack.push(num.evalNumericOp(inst))
      case inst@LoadDynamic2_W(_, _, _) =>
        throw UnsupportedOperationException(s"unsupported instruction: $inst")

      // load Local variable opcode 21 - 45
      case inst@LoadLocalVariableInstruction(_, lvIndex) =>
        val v = frame.getLocalOrElse(lvIndex, fail(BytecodeFailure.UnboundLocal, s" ${inst.toString} , ${lvIndex.toString}"))
        stack.push(v)

      // load from array (opcode 46 - 53)
      case IALOAD | LALOAD | FALOAD | DALOAD | AALOAD | BALOAD | CALOAD | SALOAD =>
        val index = stack.popOrAbort()
        val arrayref = stack.popOrAbort()
        val v = arrayOps.get(site)(arrayref, index).getOrElse:
          throwClass(ClassType.ArrayIndexOutOfBoundsException)
        stack.push(v)

      // store local variable opcode 54 - 78
      case inst@StoreLocalVariableInstruction(_, lvIndex) =>
        val v1 = stack.popOrAbort()
        frame.setLocalOrElse(lvIndex, v1, fail(BytecodeFailure.UnboundLocal, s" ${inst.toString} , ${lvIndex.toString}"))

      // store in array (opcode 79 - 86)
      case inst@(IASTORE | LASTORE | FASTORE | DASTORE | AASTORE | BASTORE | CASTORE | SASTORE) =>
        val v = stack.popOrAbort()
        val index = stack.popOrAbort()
        val arrayref = stack.popOrAbort()
        // truncate values if needed
        val value = inst match
          // bastore stores to byte and boolean arrays, elements of boolean arrays are narrowed to their lowest bit
          case BASTORE =>
            branchOpsV.boolBranch(objectOps.isNull(arrayref)) {
              v
            } {
              branchOpsV.boolBranch(isInstanceOf(arrayref, ArrayType(BooleanType))) {
                i32ops.bitAnd(v, i32ops.integerLit(1))
              } {
                convert_i32_i8(v, Overflow.Allow)
              }
            }
          case CASTORE => convert_i32_u16(v, Overflow.Allow)
          case SASTORE => convert_i32_i16(v, Overflow.Allow)
          case _ => v
        arrayOps.set(site)(arrayref, index, value).getOrElse:
          throwClass(ClassType.ArrayIndexOutOfBoundsException)

      // operand stack management instructions (opcodes 87 - 95)
      case POP =>
        stack.popOrAbort()

      case POP2 =>
        val v = stack.popOrAbort()
        if sizeOps.is32Bit(v) then {
          stack.popOrAbort()
        } else {}

      case DUP =>
        val value = stack.popOrAbort()
        stack.pushN(List(
          value, value
        ))

      case DUP_X1 =>
        val (value2, value1) = stack.pop2OrAbort()
        stack.pushN(List(
          value1, value2, value1
        ))

      case DUP_X2 =>
        val (value2, value1) = stack.pop2OrAbort()
        if sizeOps.is32Bit(value2) then {
          // form 1
          val value3 = stack.popOrAbort() // must be 32bit, currently unchecked
          stack.pushN(List(
            value1, value3, value2, value1
          ))
        } else {
          // form 2
          stack.pushN(List(
            value1, value2, value1
          ))
        }

      case DUP2 =>
        val value1 = stack.popOrAbort()
        if sizeOps.is32Bit(value1) then {
          // form 2
          val value2 = stack.popOrAbort() // must be 32bit, currently unchecked
          stack.pushN(List(
            value2, value1, value2, value1
          ))
        } else {
          // form 1
          stack.pushN(List(
            value1, value1
          ))
        }

      case DUP2_X1 =>
        val (value2, value1) = stack.pop2OrAbort() // value2 must be 32bit, currently unchecked
        if sizeOps.is32Bit(value1) then {
          // form 1
          val value3 = stack.popOrAbort() // must be 32bit, currently unchecked
          stack.pushN(List(
            value2, value1, value3, value2, value1
          ))
        } else {
          // form 2
          stack.pushN(List(
            value1, value2, value1
          ))
        }

      case DUP2_X2 =>
        // 32bit ~ category 1 computational type
        // 64bit ~ category 2 computational type
        val (value2, value1) = stack.pop2OrAbort()
        if sizeOps.is32Bit(value1) then {
          // value1 32bit
          if sizeOps.is32Bit(value2) then {
            // value2 32bit
            val value3 = stack.popOrAbort()
            if sizeOps.is32Bit(value3) then {
              // value3 32bit
              // -> form 1
              val value4 = stack.popOrAbort() // must be 32bit, currently unchecked
              stack.pushN(List(
                value2, value1, value4, value3, value2, value1
              ))
            } else {
              // value3 64bit
              // -> form 3
              stack.pushN(List(
                value2, value1, value3, value2, value1
              ))
            }
          } else {
            // value2 64bit
            throw IllegalStateException("dup2_x2 called on illegal stack: value1 category 1, value2 category 2")
          }
        } else {
          // value1 64bit
          if sizeOps.is32Bit(value2) then {
            // value2 32bit
            // -> form 2
            val value3 = stack.popOrAbort() // must be 32bit, currently unchecked
            stack.pushN(List(
              value1, value3, value2, value1
            ))
          } else {
            // value2 64bit
            // -> form 4
            stack.pushN(List(
              value1, value2, value1
            ))
          }
        }

      case SWAP =>
        val (value2, value1) = stack.pop2OrAbort()
        stack.pushN(List(
          value1, value2
        ))

      // Arithmetic Ops opcode 96 - 115
      case inst if 96 <= inst.opcode && inst.opcode <= 115 =>
        val (v1, v2) = stack.pop2OrAbort()
        stack.push(num.evalNumericBinOp(() => throwClassWithMessage(ClassType.ArithmeticException, "/ by zero"))(inst, v1, v2))

      // Negation Ops opcode 116 - 119
      case inst if 116 <= inst.opcode && inst.opcode <= 119 =>
        val v1 = stack.popOrAbort()
        stack.push(num.evalNumericUnOp(inst, v1))

      // Bitshift Ops opcode 120 - 131
      case inst if 120 <= inst.opcode && inst.opcode <= 131 =>
        val (v1, v2) = stack.pop2OrAbort()
        stack.push(num.evalNumericBinOp(() => throwClassWithMessage(ClassType.ArithmeticException, "/ by zero"))(inst, v1, v2))

      // iinc opcode 132
      case inst@IINC(lvIndex, constValue) =>
        val toInc = frame.getLocalOrElse(lvIndex, fail(BytecodeFailure.UnboundLocal, s" ${inst.toString} , ${lvIndex.toString}"))
        frame.setLocalOrElse(lvIndex, i32ops.add(toInc, i32ops.integerLit(constValue)), fail(BytecodeFailure.UnboundLocal, s" ${inst.toString} , ${lvIndex.toString}"))

      // Conversions opcode 133 - 147
      case inst if 133 <= inst.opcode && inst.opcode <= 147 =>
        val v1 = stack.popOrAbort()
        stack.push(num.evalConvertOp(inst, v1))

      // Numeric Comparison opcode 148 - 152
      case inst if 148 <= inst.opcode && inst.opcode <= 152 =>
        val (v1, v2) = stack.pop2OrAbort()
        stack.push(num.evalNumericBinOp(() => throwClassWithMessage(ClassType.ArithmeticException, "/ by zero"))(inst, v1, v2))

      // Branching opcode 153 - 166
      case IFEQ(branchoffset) =>
        handleIfCondInst(eqOps.equ, pc + branchoffset)
      case IFNE(branchoffset) =>
        handleIfCondInst(eqOps.neq, pc + branchoffset)
      case IFLT(branchoffset) =>
        handleIfCondInst(compareOps.lt, pc + branchoffset)
      case IFGE(branchoffset) =>
        handleIfCondInst(compareOps.ge, pc + branchoffset)
      case IFGT(branchoffset) =>
        handleIfCondInst(compareOps.gt, pc + branchoffset)
      case IFLE(branchoffset) =>
        handleIfCondInst(compareOps.le, pc + branchoffset)
      case IF_ICMPEQ(branchoffset) =>
        handleIfCmpInst(eqOps.equ, pc + branchoffset)
      case IF_ICMPNE(branchoffset) =>
        handleIfCmpInst(eqOps.neq, pc + branchoffset)
      case IF_ICMPLT(branchoffset) =>
        handleIfCmpInst(compareOps.lt, pc + branchoffset)
      case IF_ICMPGE(branchoffset) =>
        handleIfCmpInst(compareOps.ge, pc + branchoffset)
      case IF_ICMPGT(branchoffset) =>
        handleIfCmpInst(compareOps.gt, pc + branchoffset)
      case IF_ICMPLE(branchoffset) =>
        handleIfCmpInst(compareOps.le, pc + branchoffset)
      case IF_ACMPEQ(branchoffset) =>
        handleIfCmpInst(eqOps.equ, pc + branchoffset)
      case IF_ACMPNE(branchoffset) =>
        handleIfCmpInst(eqOps.neq, pc + branchoffset)

      // JUMPS opcode 167 - 171
      case GOTO(branchoffset) =>
        jump(pc + branchoffset)
      // subroutines (javac up to Java 5 compiles finally blocks to jsr/ret): the return address is the pc of the
      // instruction after the jsr, represented by an int. ret jumps to the return address; if the address is not a
      // single value (the states of several jsr were joined), ret jumps to the return sites of all jsr that call
      // the subroutine of the ret. javac emits subroutines as contiguous code, so the subroutine of a ret starts at
      // the largest jsr target before it (all return sites of the method if there is none).
      case JSR(branchoffset) =>
        stack.push(i32ops.integerLit(pc + 3))
        jump(pc + branchoffset)
      case inst@RET(lvIndex) =>
        val address = frame.getLocalOrElse(lvIndex, fail(BytecodeFailure.UnboundLocal, s" ${inst.toString} , ${lvIndex.toString}"))
        val body = mth.body.get
        val jsrs = body.collectWithIndex {
          case org.opalj.br.PCAndInstruction(jsrPC, j: JSRInstruction) => (jsrPC + j.branchoffset, j.indexOfNextInstruction(jsrPC)(using body))
        }
        val starts = jsrs.map(_._1).filter(_ <= pc)
        val returnSites = (if starts.isEmpty then jsrs else jsrs.filter(_._1 == starts.max)).map(_._2).distinct.toList
        if returnSites.isEmpty then throw IllegalStateException(s"ret without jsr in ${mth.toJava}")
        handleSwitch(address, returnSites.init.map(r => (r, r)), returnSites.last)

      // each case is a separate branch that jumps to its target, such that an interpreter whose index describes
      // several values jumps to every target whose key may match
      case TABLESWITCH(defaultOffset, low, high, jumpOffsets) =>
        val index = stack.popOrAbort()
        handleSwitch(index, jumpOffsets.iterator.zipWithIndex.map((offset, i) => (low + i, pc + offset)).toList, pc + defaultOffset)

      case LOOKUPSWITCH(defaultOffset, npairs) =>
        val key = stack.popOrAbort()
        handleSwitch(key, npairs.iterator.map(pair => (pair.key, pc + pair.value)).toList, pc + defaultOffset)

      // return instructions
      case IRETURN | LRETURN | FRETURN | DRETURN | ARETURN =>
        val returnValue = stack.popOrAbort()
        stack.clearCurrentOperandFrame()
        stack.push(returnValue)
        throwWithState(JvmExcept.Return(returnValue, _))
      case RETURN =>
        stack.clearCurrentOperandFrame()
        throwWithState(JvmExcept.Return(voidOps.value(), _))

  // fields, invocations, objects, exceptions, monitors and the instructions from opcode 178 on
  private def evalGlobal(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
    implicit val site: Site = Site.Instruction(mth, pc)
    inst match
      // Load and Store Statics opcode 178 - 179
      case GETSTATIC(declaringClass, name, fieldType) =>
        val ident = FieldIdent(declaringClass, name, fieldType)
        val resolvedField = resolveField(ident, mth.classFile.thisType)
        if !requiresInitialization(resolvedField.classFile.thisType) then
          stack.push(staticFieldOfUninitializedClass(resolvedField))
        else
          val addr = getStaticFieldAddr(mth.classFile.thisType, mth, ident)
          val v = store.readOrElse(addr, fail(BytecodeFailure.UnboundStaticVar, name))
          stack.push(v)

      case PUTSTATIC(declaringClass, name, fieldType) =>
        val ident = FieldIdent(declaringClass, name, fieldType)
        // field resolution (§5.4.3.2) also performs access control
        val field = resolveField(ident, mth.classFile.thisType)
        if field.isNotStatic then
          throwClass(ClassTypeValues.IncompatibleClassChangeError)
        // the omitted requirement was added in java 7
        if field.isFinal && !(field.classFile == mth.classFile /* && mth.isStaticInitializer */) then
          throwClass(ClassTypeValues.IllegalAccessError)
        val v = narrowToFieldType(stack.popOrAbort(), fieldType)
        if requiresInitialization(field.classFile.thisType) then
          val addr = getStaticFieldAddr(mth.classFile.thisType, mth, ident)
          store.write(addr, v)

      // Load and Store Fields opcode 180 - 181
      case GETFIELD(declaringClass, name, fieldType) =>
        val ident = FieldIdent(declaringClass, name, fieldType)
        val obj = stack.popOrAbort()
        // typeOps currently can't deal with nulls, so this needs to be checked first
        branchOpsUnit.boolBranch(objectOps.isNull(obj)) {} {
          if typeOps.typeOf(obj).isArrayType then
            throwClass(ClassTypeValues.LinkageError)
        }
        val field = resolveField(ident, mth.classFile.thisType)
        if field.isStatic then
          throwClass(ClassTypeValues.IncompatibleClassChangeError)
        val v = objectOps.getField(site, mth.classFile)(obj, ident)
        stack.push(v)

      case PUTFIELD(declaringClass, name, fieldType) =>
        val ident = FieldIdent(declaringClass, name, fieldType)
        val value = narrowToFieldType(stack.popOrAbort(), fieldType)
        val obj = stack.popOrAbort()
        val field = resolveField(ident, mth.classFile.thisType)
        runAccessControl(field, mth)
        if field.isStatic then
          throwClass(ClassTypeValues.IncompatibleClassChangeError)
        // the omitted requirement was added in java 7
        if field.isFinal && !(field.classFile == mth.classFile /* && mth.isConstructor */) then
          throwClass(ClassTypeValues.IllegalAccessError)
        objectOps.setField(site, mth.classFile)(obj, ident, value).option(fail(BytecodeFailure.FieldNotFound, ident.toString))(identity)

      // Invoke Functions opcode 182 - 186
      case INVOKESTATIC(declaringClass, isInterface, name, descriptor) =>
        // correct java 6 semantics would require no special handling for interface calls and to always use resolveMethod.
        // however, this breaks our tests and aligning the semantics with later java versions is the easiest solution here
        val resolvedMethod = if isInterface || project.classHierarchy.isInterface(declaringClass).isYes then
          resolveInterfaceMethod(StaticMethodDeclaration(declaringClass, name, descriptor), mth.classFile.thisType)
        else resolveMethod(StaticMethodDeclaration(declaringClass, name, descriptor), mth.classFile.thisType)
        ensureInitialization(mth)(resolvedMethod.classFile.thisType)
        if resolvedMethod.isAbstract || resolvedMethod.isNotStatic then
          throwClass(ClassTypeValues.IncompatibleClassChangeError)
        val args = stack.popNOrAbort(descriptor.parametersCount)
        val ret = invoke(resolvedMethod, args)
        if !descriptor.returnType.isVoidType then
          stack.push(ret)

      case INVOKEVIRTUAL(declaringClass, name, methodDescriptor) =>
        handleObjectInvocation(mth)(declaringClass, name, methodDescriptor)(InvokeType.Virtual)

      case INVOKESPECIAL(declaringClass, isInterface, name, methodDescriptor) =>
        handleObjectInvocation(mth)(declaringClass, name, methodDescriptor)(InvokeType.Special(isInterface))

      case INVOKEINTERFACE(declaringClass, name, methodDescriptor) =>
        handleObjectInvocation(mth)(declaringClass, name, methodDescriptor)(InvokeType.Interface)

      case inst: INVOKEDYNAMIC if switchBootstrap(inst).isDefined =>
        val restart = stack.popOrAbort()
        val selector = stack.popOrAbort()
        stack.push(patternSwitch(switchBootstrap(inst).get, inst.bootstrapMethod.arguments, selector, restart))

      case inst: INVOKEDYNAMIC =>
        // OPAL rewrites the invokedynamic instructions generated by javac for lambdas, method references,
        // string concatenation and records into ordinary bytecode when it loads the class files. The pattern-matching
        // switches (SwitchBootstraps) are handled above, all remaining invokedynamic instructions are unsupported.
        throw UnsupportedOperationException(s"unsupported instruction: invokedynamic ${inst.bootstrapMethod}")

      // NEW opcode 187
      case NEW(classType) =>
        runAccessControl(classType, mth)
        if project.classHierarchy.isInterface(classType).isYesOrUnknown || getClassFile(classType).isAbstract then
          throwClass(ClassTypeValues.InstantiationError)
        ensureInitialization(mth)(classType)
        stack.push(createObject(classType))

      // Arrays opcode 188 - 190
      case NEWARRAY(componentType) =>
        handleNewArray(componentType)

      case ANEWARRAY(componentType) =>
        runAccessControl(componentType, mth)
        handleNewArray(componentType)

      case ARRAYLENGTH =>
        val array = stack.popOrAbort()
        stack.push(arrayOps.length(site)(array))

      // athrow opcode 191
      case ATHROW =>
        val objectref = stack.popOrAbort()
        // if the exception is null, a NPE has to be thrown instead
        branchOpsUnit.boolBranch(objectOps.isNull(objectref)) {
          throwClass(ClassType.NullPointerException)
        } {
          throwObject(objectref, currentPC)
        }

      // checkcast opcode 192
      case CHECKCAST(referenceType) =>
        val objectref = stack.peekOrAbort()
        branchOpsUnit.boolBranch(objectOps.isNull(objectref)) {} {
          // not null
          // this performs access control, the type should be resolved by opal
          resolveClass(referenceType, mth.classFile.thisType)
          branchOpsUnit.boolBranch(isInstanceOf(objectref, referenceType)) {} {
            throwClass(ClassType.ClassCastException)
          }
        }
        // the value that passes the check is null or an instance of the type
        stack.popOrAbort()
        stack.push(castValue(objectref, referenceType))

      // instanceof opcode 193
      case INSTANCEOF(referenceType) =>
        val objectref = stack.popOrAbort()
        branchOpsUnit.boolBranch(objectOps.isNull(objectref)) {
          stack.push(i32ops.integerLit(0))
        } {
          // this performs access control, the type should be resolved by opal
          resolveClass(referenceType, mth.classFile.thisType)
          // not null
          stack.push(isInstanceOf(objectref, referenceType))
        }

      // monitorenter opcode 194, monitorexit opcode 195
      // the interpreter is single-threaded, hence locking a monitor always succeeds immediately.
      // we only need to check for null references (and ignore IllegalMonitorStateExceptions,
      // which javac-generated code never triggers). The instances record the monitors that the thread holds
      // (monitorEntered, monitorExited), e.g., for Thread.holdsLock.
      case MONITORENTER | MONITOREXIT =>
        val objectref = stack.popOrAbort()
        branchOpsUnit.boolBranch(objectOps.isNull(objectref)) {
          throwClass(ClassType.NullPointerException)
        } {
          if inst == MONITORENTER then monitorEntered(objectref) else monitorExited(objectref)
        }

      // WIDE opcode 196
      case WIDE =>
        // opal should handle everything when loading the class, so we need to do nothing
        ()

      // multianewarray opcode 197
      case MULTIANEWARRAY(arrayType, dimensions) =>
        runAccessControl(arrayType, mth)
        val dims = stack.popNOrAbort(dimensions)
        dims.foreach: dim =>
          branchOpsUnit.boolBranch(compareOps.lt(dim, i32ops.integerLit(0))) {
            throwClass(ClassType.NegativeArraySizeException)
          } {}
        val arrayref = createMultiArray(arrayType, dims)
        stack.push(arrayref)

      // ifnull, ifnonnull opcode 198 - 199
      case IFNULL(branchoffset) =>
        handleIfInst(objectOps.isNull, pc + branchoffset)
      case IFNONNULL(branchoffset) =>
        val v = stack.popOrAbort()
        val flag = objectOps.isNull(v)
        branchOpsUnit.boolBranch(flag) {} {
          jump(pc + branchoffset)
        }

      // goto_w opcode 200
      case GOTO_W(branchoffset) =>
        jump(pc + branchoffset)

      // jsr_wt opcode 201
      case JSR_W(branchoffset) =>
        stack.push(i32ops.integerLit(pc + 5))
        jump(pc + branchoffset)

      // breakpoint
      case inst if inst.opcode == 202 =>
        ()

  // OPAL rewrites the toString method of records (ObjectMethods.bootstrap) into bytecode that starts with the constant
  // "<binary simple name>[", e.g., "Outer$Point[" for nested records. The JDK uses Class.getSimpleName instead ("Point[").
  private def fixRecordToStringPrefix(mth: Method, value: String): String =
    if mth != null && mth.isSynthetic && mth.name.startsWith("$object_methods$toString") && value.endsWith("[") && value.contains('$') then
      value.substring(value.lastIndexOf('$') + 1)
    else value

  // whether a non-null reference is an instance of the given type, as an int value (0 or 1)
  // putfield and putstatic store ints to fields of smaller types like the JVM: boolean fields keep the lowest bit,
  // byte, char and short fields are truncated
  private def narrowToFieldType(v: V, fieldType: FieldType): V = fieldType match
    case BooleanType => i32ops.bitAnd(v, i32ops.integerLit(1))
    case ByteType => convert_i32_i8(v, Overflow.Allow)
    case CharType => convert_i32_u16(v, Overflow.Allow)
    case ShortType => convert_i32_i16(v, Overflow.Allow)
    case _ => v

  // the value after a successful checkcast to the type, which is an instance of the type or null. By default the
  // value itself; an interpreter may refine it (e.g., remove the objects that are no instances)
  protected def castValue(objectref: V, referenceType: ReferenceType): V = objectref

  // the bootstrap method of a pattern-matching switch: typeSwitch or enumSwitch of java.lang.runtime.SwitchBootstraps
  private def switchBootstrap(inst: INVOKEDYNAMIC): Option[String] = inst.bootstrapMethod.handle match
    case InvokeStaticMethodHandle(ClassType("java/lang/runtime/SwitchBootstraps"), _, name @ ("typeSwitch" | "enumSwitch"), _) => Some(name)
    case _ => None

  // the call site of SwitchBootstraps.typeSwitch/enumSwitch (JDK 21) for (selector, restart): -1 if the selector is
  // null, otherwise the index of the first label from restart on that the selector matches, or the number of labels
  // if it matches none; IndexOutOfBoundsException if restart is not within [0, number of labels]. Labels: a class
  // matches its instances, an Integer matches numbers and characters with its value (SwitchBootstraps.integerEqCheck),
  // a String matches the strings equal to it (Objects.equals), and with enumSwitch the enum constant of that name.
  private def patternSwitch(bootstrap: String, labels: Seq[BootstrapArgument], selector: V, restart: V)(using site: Site, fixed: Fixed): V =
    def static(cls: String, name: String, desc: String, args: Seq[V]): V =
      val c = ClassType(cls)
      val m = project.classFile(c).flatMap(_.findMethod(name, MethodDescriptor(desc))).getOrElse(throw UnsupportedOperationException(s"$cls.$name$desc not found"))
      ensureInitialization(m)(c)
      invoke(m, args)
    def matches(label: BootstrapArgument): V = label match
      case ConstantClass(t) => isInstanceOf(selector, t)
      case ConstantInteger(v) =>
        static("java/lang/runtime/SwitchBootstraps", "integerEqCheck", "(Ljava/lang/Object;Ljava/lang/Integer;)Z",
          Seq(selector, static("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", Seq(i32ops.integerLit(v)))))
      case ConstantString(s) if bootstrap == "enumSwitch" =>
        val enumName = project.classFile(ClassType("java/lang/Enum")).flatMap(_.findMethod("name", MethodDescriptor("()Ljava/lang/String;"))).get
        static("java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", Seq(invoke(enumName, Seq(selector)), makeStringObj(s)))
      case ConstantString(s) =>
        static("java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", Seq(selector, makeStringObj(s)))
      // qualified enum constants of typeSwitch (dynamic constants of EnumDesc)
      case l => throw UnsupportedOperationException(s"unsupported label of a pattern-matching switch: $l")
    // the first label from i on that matches (labels before restart are skipped)
    def from(i: Int): V =
      if i == labels.size then i32ops.integerLit(i)
      else
        val matched = branchOpsV.boolBranch(compareOps.gt(restart, i32ops.integerLit(i)))(i32ops.integerLit(0))(matches(labels(i)))
        branchOpsV.boolBranch(matched)(i32ops.integerLit(i))(from(i + 1))
    branchOpsV.boolBranch(compareOps.lt(restart, i32ops.integerLit(0)))(throwClass(ClassType("java/lang/IndexOutOfBoundsException"))):
      branchOpsV.boolBranch(compareOps.gt(restart, i32ops.integerLit(labels.size)))(throwClass(ClassType("java/lang/IndexOutOfBoundsException"))):
        branchOpsV.boolBranch(objectOps.isNull(selector))(i32ops.integerLit(-1))(from(0))

  private def isInstanceOf(objectref: V, referenceType: ReferenceType): V =
    typeOps.ifInstanceOf(objectref, referenceType)(i32ops.integerLit(1))(i32ops.integerLit(0))

  // returns the class file of a given type or throws an exception
  def getClassFile(classType: ClassType)(using Site): ClassFile =
    project.classFile(classType).getOrElse:
      throwClass(ClassTypeValues.NoClassDefFoundError)

  // ensures that the static initializer of a given class has been invoked
  // and its static fields have been added to the static address map and store
  def ensureInitialization(mth: Method)(classType: ClassType)(using Fixed, Site): Unit =
    if !requiresInitialization(classType) then return
    try classInitializationState.get((), classType).option(initializeClass(mth)(classType)): state =>
      ifMaybeUninitialized(classType, state)(initializeClass(mth)(classType)):
        ifInitializationFailed(_)(throwInitializationError(classType))
    catch case _: NoSuchElementException =>
      // this should happen iff this is the first initialization of a class, initialize tables
      classInitializationState.putNew(())
      staticFieldTable.putNew(())
      initializeClass(mth)(classType)

  // expects unit to be present in the state and field tables
  def initializeClass(mth: Method)(classType: ClassType)(using fixed: Fixed, site: Site): Unit =
    // need to make sure the class is registered in the table to avoid exceptions
    classInitializationState.set((), classType, initState(InitializationResult.Ongoing))
    val cf = getClassFile(classType)
    // ensure initialization of superclass first; if it fails, this class is erroneous too (JVM spec §5.5 step 7)
    cf.superclassType.foreach: superclass =>
      except.tryCatch {
        ensureInitialization(mth)(superclass)
      } {
        case JvmExcept.ThrowObject(obj, _, state) =>
          restoreExceptionState(state)
          classInitializationState.set((), classType, initState(InitializationResult.Failure))
          throwObject(obj, currentPC)
        case e => except.throws(e)
      }
    // initialize all static fields to their default value
    cf.fields.filter: field =>
      ACC_STATIC.isSet(field.accessFlags)
    .foreach: field =>
      val ident = field.getIdent
      val addr = staticAlloc(Site.StaticInitialization(ident))
      staticFieldTable.set((), ident, addr)
      store.write(addr, fieldValue(field))
    // add class as initialized for different calls to this function
    // not every class has a static initializer, need to only invoke it if it exists
    cf.staticInitializer.foreach: mth =>
      except.tryCatch {
        // static initializers are void
        val _ = invoke(mth, Seq())
      } {
        case JvmExcept.ThrowObject(obj, _, state) =>
          restoreExceptionState(state)
          classInitializationState.set((), classType, initState(InitializationResult.Failure))
          // JVM spec §5.5 step 11: errors are rethrown, other exceptions are wrapped in an ExceptionInInitializerError
          branchOpsUnit.boolBranch(isInstanceOf(obj, ClassType("java/lang/Error"))) {
            throwObject(obj, currentPC)
          } {
            val error = createThrowable(ClassType.ExceptionInInitializerError, None)
            objectOps.setField(site, getClassFile(ClassType.Throwable))(error, FieldIdent.ThrowableCause, obj)
            throwObject(error, currentPC)
          }
        case e => except.throws(e)
      }
    // if nothing was thrown, the initialization was successful
    classInitializationState.set((), classType, initState(InitializationResult.Success))
    classInitialized(classType)

  // a later initialization of a class whose initialization failed throws a NoClassDefFoundError, whose cause is an
  // ExceptionInInitializerError that stands for the original failure (as in HotSpot)
  private def throwInitializationError(classType: ClassType)(using site: Site): Nothing =
    val error = createThrowable(ClassTypeValues.NoClassDefFoundError, Some(s"Could not initialize class ${classType.toJava}"))
    val cause = createThrowable(ClassType.ExceptionInInitializerError, None)
    objectOps.setField(site, getClassFile(ClassType.Throwable))(error, FieldIdent.ThrowableCause, cause)
    throwObject(error, currentPC)

  // An abstract initialization state can describe a class that is not initialized on some paths (the join of a state
  // in which the class is initialized and one in which it is not): then the analysis must both run the initialization
  // (`uninitialized`) and continue with the class initialized (`initialized`, with the state of the initialized
  // paths). Otherwise only `initialized`.
  protected def ifMaybeUninitialized(classType: ClassType, state: InitState)(uninitialized: => Unit)(initialized: InitState => Unit): Unit =
    initialized(state)

  // classes whose static initializer should not be executed, because the interpreter models them
  protected def requiresInitialization(classType: ClassType): Boolean = true

  // the value of a static field of a class that is not initialized by the interpreter (see requiresInitialization)
  protected def staticFieldOfUninitializedClass(field: Field)(using Site): V =
    throw UnsupportedOperationException(s"static field ${field.toJava} of a class that is not initialized")

  // called after a class has been initialized successfully, e.g., to set up the parts of the JDK that the VM
  // initializes (System.out)
  protected def classInitialized(classType: ClassType)(using Fixed, Site): Unit = ()

  // the object of type java.lang.invoke.MethodHandle that represents the given constant method handle.
  // OPAL's rewriting of records generates such constants.
  def methodHandleObject(handle: MethodHandle)(using site: Site): V =
    throw UnsupportedOperationException(s"unsupported instruction: ldc of method handle $handle")

  // allocates an object of the given class without running a constructor.
  // all instance fields (including inherited ones) are initialized to their default values.
  def createObject(classType: ClassType)(using site: Site): V =
    val cf = getClassFile(classType)
    val instanceFields = project.classHierarchy.allSuperclassesIterator(classType, true)(using project).toSeq.distinct.flatMap(_.fields.filter(_.isNotStatic))
    objectOps.makeObject(objAlloc(site), cf, buildFieldSeq(instanceFields))

  // the object of type java.lang.Class that represents the given type.
  // the generic implementation allocates a fresh object, interpreters that track class objects precisely override this.
  def classObject(t: Type)(using site: Site): V =
    createObject(ClassType.Class)

  // handle invoke{interface, special, virtual}, including all side effects
  // the descriptor of the last invokevirtual, invokespecial or invokeinterface instruction, which gives the types of
  // the arguments of signature polymorphic methods (MethodHandle.invokeExact): their models read it before they
  // invoke other methods
  var invokedDescriptor: MethodDescriptor = MethodDescriptor.NoArgsAndReturnVoid

  private def handleObjectInvocation(mth: Method)(declaringClass: ReferenceType, name: String, methodDescriptor: MethodDescriptor)(invType: InvokeType)(using site: Site)(using Fixed): Unit =
    invokedDescriptor = methodDescriptor
    val numArgs = methodDescriptor.parametersCount
    val args = stack.popNOrAbort(numArgs)
    val obj = stack.popOrAbort()
    invType match
      case InvokeType.Special(_) if mth.classFile.isInterfaceDeclaration && name != "<init>" => checkInterfaceSpecialReceiver(obj, mth.classFile)
      case _ => ()
    val ret = objectOps.invokeMethod(site, invType, mth.classFile)(StaticMethodDeclaration(declaringClass.mostPreciseClassType, name, methodDescriptor), obj, args)(invokeWrapper)
    if !methodDescriptor.returnType.isVoidType then
      stack.push(ret)

  // invokespecial in an interface: the receiver must be a subtype of the interface (checked by the linking of the
  // object operations, selectMethodForInvocation); the concrete interpreter checks it before with the message of the VM
  protected def checkInterfaceSpecialReceiver(obj: V, callingInterface: ClassFile)(using Site): Unit = ()

  private def handleNewArray(componentType: FieldType)(using Site): Unit =
    val count = stack.popOrAbort()
    val arrayref = branchOpsV.boolBranch(compareOps.lt(count, i32ops.integerLit(0))) {
      throwClass(ClassType.NegativeArraySizeException)
    } {
      createArray(count, componentType)
    }
    stack.push(arrayref)

  private def runAccessControl(e: Field | Method | ReferenceType, mth: Method)(using Site): Unit =
    if !accessControl(e, mth.classFile.thisType) then
      throwClass(ClassTypeValues.IllegalAccessError)

  def createArray(size: V, componentType: FieldType)(using site: Site): V =
    arrayOps.makeArray(site)(arrayAlloc(site), defaultValue(componentType), ArrayType(componentType), size)

  // the element supplier is passed by name, such that every element of the outer array is a separate inner array
  private def createMultiArray(arrayType: ArrayType, dims: List[V])(using site: Site): V = dims match
    case size :: Nil => arrayOps.makeArray(site)(arrayAlloc(site), defaultValue(arrayType.componentType), arrayType, size)
    case size :: xs => arrayOps.makeArray(site)(arrayAlloc(site), createMultiArray(arrayType.componentType.asArrayType, xs), arrayType, size)
    case Nil => throw IllegalStateException("dims.size must be >= 1 at all times")

  def invokeWrapper(using Site)(obj: V, mth: Method, args: Seq[V])(using Fixed): V =
    invoke(mth, obj +: args)

  // the thread entered or exited the monitor of the object (monitorenter, monitorexit, synchronized methods)
  protected def monitorEntered(obj: V): Unit = ()
  protected def monitorExited(obj: V): Unit = ()

  // models of methods whose semantics are not (or cannot be) given by their bytecode, most importantly native methods.
  // returns None if the method has no model and should be executed normally.
  // for void methods, models must return voidOps.value().
  def invokeModel(mth: Method, args: Seq[V])(using site: Site)(using Fixed): Option[V] = None

  // every invoke instruction will call this function
  // args contains the receiver as first element for non-static methods
  def invoke(mth: Method, args: Seq[V])(using site: Site)(using Fixed): V =
    // we are currently unable to properly deal with System.exit
    if mth.classFile.thisType == ClassTypeValues.System && mth.name == "exit" then
      fail(AbortEval.Exit(args.head), "System.exit")

    invokeModel(mth, args) match
      case Some(ret) => return ret
      case None => ()

    val body = mth.body.getOrElse:
      if mth.isNative then
        fail(AbortEval.Native(mth), s"native method encountered: ${mth.toJava}")
      else
        throw UnsupportedOperationException(s"body of ${mth.toString} is empty")

    val callerPC = currentPC
    val callerFrameState = frameEffects.getState
    except.tryCatch {
      stack.withNewFrame(0):
        frame.withNew(0, initialLocals(mth, args, body.maxLocals).zipWithIndex.map((x, y) => (y, x)), site):
          enterMethodIn(0, mth, calleeContext(mth, args))
          if mth.descriptor.returnType.isVoidType then
            voidOps.value()
          else
            stack.popOrAbort()
    } {
      // exceptions that leave the callee are raised by the invoke instruction of the caller
      // the exception continues with the heap of the callee, but with the operand stack and locals of the caller
      case JvmExcept.ThrowObject(exc, _, state) =>
        restoreExceptionState(state)
        frameEffects.setState(callerFrameState)
        throwObject(exc, callerPC)
      case exc => except.throws(exc)
    }

  // the local variable array of a method invocation, see JVM spec §2.6.1:
  // arguments are stored starting at index 0, values of type long and double occupy two consecutive slots.
  // the remaining slots up to max_locals are filled with dummy values that are never read by verified code.
  private def initialLocals(mth: Method, args: Seq[V], maxLocals: Int): Seq[V] =
    val paramTypes = if mth.isStatic then mth.parameterTypes else mth.classFile.thisType +: mth.parameterTypes
    if paramTypes.size != args.size then
      throw IllegalArgumentException(s"method ${mth.toJava} expects ${paramTypes.size} arguments, but got ${args.size}")
    val locals = scala.collection.mutable.ArrayBuffer[V]()
    args.zip(paramTypes).foreach: (arg, ty) =>
      locals += arg
      if ty.computationalType.operandSize == 2 then
        locals += unusedLocal
    while locals.size < maxLocals do
      locals += unusedLocal
    locals.toSeq

  private def unusedLocal: V = i32ops.integerLit(0)

  // external entrypoint to invoke a function, expecting its arguments on the stack
  def invokeExternal(mth: Method): V = external:
    val args = stack.popNOrAbort(stack.size)
    implicit val site: Site = Site.External
    invoke(mth, args)

  def evalExternal(inst: Instruction): Unit = external:
    eval(inst, null, 0)

  // wraps eval in fixed
  inline def evalFix(inst: Instruction, mth: Method, pc: Int)(using fixed: Fixed): FixOut =
    fixed(FixIn.Eval(inst, mth, pc))

  private def fixed: Fixed = fixpoint:
    case FixIn.Eval(inst, mth, pc) =>
      eval(inst, mth, pc)
      FixOut.Eval()
    case FixIn.Jump(pc, mth, ctx) =>
      val saved = currentContext
      currentContext = ctx
      try enterMethod_open(pc, mth)
      catch case e: SturdyThrowable =>
        // a computation that only throws leaves the state of the effects in the canonical form of thrown states
        // (leaveThrownState): when all alternatives of a join throw, the operand stack is restored to its state before
        // the join (e.g., the receiver of an invocation that only throws), and the fixpoint joins the output state of
        // the node with the output states of the other iterations of the node, where the operand stack holds the
        // values of other instructions (e.g., the int or long that the method returns), which yields untyped values.
        leaveThrownState()
        throw e
      finally currentContext = saved
      FixOut.Jump()
    case FixIn.Exception =>
      throw IllegalStateException("FixIn.Exception is not evaluated")

  inline def external[A](f: Fixed ?=> A): A = f(using fixed)

  // the context of the code that the interpreter evaluates (FixIn.Jump): the context of the invocation of its method
  protected var currentContext: List[Site] = Nil
  def invocationContext: List[Site] = currentContext

  // the context of an invocation of the method with the arguments (the receiver first): the context of the caller,
  // unless the analysis distinguishes the invocations (e.g., by the allocation sites of their receivers)
  def calleeContext(mth: Method, args: Seq[V]): List[Site] = currentContext

  // wraps run_open in fixed (in the current context: pc is a jump target in the method that is being evaluated)
  def enterMethod(pc: Int, mth: Method)(using fixed: Fixed): Unit = enterMethodIn(pc, mth, currentContext)

  def enterMethodIn(pc: Int, mth: Method, ctx: List[Site])(using fixed: Fixed): Unit =
    fixed(FixIn.Jump(pc, mth, ctx)) match
      case FixOut.Jump() => ()
      case out => throw new MatchError(out)

  def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
    except.tryCatch {
      runBody(pc, mth)
    } {
      exceptionHandler(mth)
    }

  def exceptionHandler(mth: Method)(using Fixed): JvmExcept[V] => Unit

  // the exception handlers that are active at the given pc, in the order in which they have to be tried (JVM spec §2.10).
  // handlers without catch type (finally) must not be tried after typed handlers, they are interleaved in table order.
  def activeExceptionHandlers(mth: Method, pc: Int): Seq[ExceptionHandler] =
    mth.body.get.exceptionHandlers.filter(h => h.startPC <= pc && pc < h.endPC)

  // whether the current block should end before the instruction at pc, continuing with a jump to pc
  protected def endsBlockBefore(mth: Method, pc: Int): Boolean = false

  // evaluates each instruction of the given method's body, starting with pc.
  // the evaluation of a basic block ends when an instruction throws (jumps, returns and exceptions are modeled as JvmExcept)
  protected def runBody(startPC: Int, mth: Method)(using Fixed): Unit =
    val body = mth.body.getOrElse:
      throw IllegalStateException(s"method $mth has no body")
    val instructions = body.instructions
    var pc = startPC
    while pc < instructions.length do
      val currInst = instructions(pc)
      if currInst == null then
        throw IllegalStateException(s"can't find instruction with pc $pc in ${mth.toJava}")
      if pc != startPC && endsBlockBefore(mth, pc) then
        jump(pc)
      frame.setData(pc)
      evalFix(currInst, mth, pc)
      // instructions without fall-through successor (goto, return, athrow, switch) always throw,
      // so we only reach this point for instructions that continue with the next instruction
      pc = currInst.indexOfNextInstruction(pc)(using body)
    throw IllegalStateException(s"fell off the end of the code of ${mth.toJava}")

  def defaultValue: FieldType => V =
    case _: CTIntType => i32ops.integerLit(0)
    case LongType => i64ops.integerLit(0)
    case FloatType => f32ops.floatingLit(0)
    case DoubleType => f64ops.floatingLit(0)
    case _: ReferenceType => objectOps.makeNull()

  // determines the value of a field
  // its constant value if it exists, the type's default value otherwise
  def fieldValue(field: Field)(using Site): V =
    field.constantFieldValue.map:
      valueFromConstField
    .getOrElse(defaultValue(field.fieldType))

  // literals for numeric types, the site is needed to allocate a string
  // TODO: consider handling constant strings differently
  def valueFromConstField(using Site): ConstantFieldValue[?] => V =
    case ConstantDouble(d) => f64ops.floatingLit(d)
    case ConstantFloat(f) => f32ops.floatingLit(f)
    case ConstantInteger(i) => i32ops.integerLit(i)
    case ConstantLong(l) => i64ops.integerLit(l)
    case ConstantString(s) => makeStringObj(s)

  // string literal (ldc and ConstantValue attributes). string literals are interned (JLS §3.10.5)
  def makeStringObj(value: String)(using site: Site): V =
    internString(value)(createStringObj(value))

  // interning of string literals. the generic implementation does not intern strings.
  def internString(value: String)(create: => V): V = create

  // creates a new java.lang.String object with the given content.
  // since Java 9, strings are represented by a byte array and a coder (compact strings, JEP 254):
  // LATIN1 (coder 0) stores one byte per character, UTF16 (coder 1) stores two bytes per character.
  // the byte order of UTF16 strings is that of the JDK (utf16BigEndian).
  // up to Java 8, strings are represented by a char array without coder.
  // the byte order of the UTF16 strings of the JDK: StringUTF16 reads it from its native method isBigEndian (e.g., in
  // JDK 21), which the concrete interpreter models to return true, or from Unsafe.isBigEndian (e.g., in JDK 25:
  // UnsafeConstants.BIG_ENDIAN, which the concrete interpreter models to be false)
  lazy val utf16BigEndian: Boolean =
    project.classFile(ClassType("java/lang/StringUTF16")).exists(_.methods.exists(m => m.name == "isBigEndian" && m.isNative))

  def createStringObj(value: String)(using site: Site): V =
    val stringCF = getClassFile(ClassType.String)
    if stringCF.findField("coder").isEmpty then
      val chars = arrayOps.makeArray(site)(arrayAlloc(site), defaultValue(CharType), ArrayType(CharType), i32ops.integerLit(value.length))
      value.zipWithIndex.foreach: (c, index) =>
        arrayOps.set(site)(chars, i32ops.integerLit(index), i32ops.integerLit(c.toInt))
      val stringObj = createObject(ClassType.String)
      objectOps.setField(site, stringCF)(stringObj, FieldIdent(ClassType.String, "value", ArrayType(CharType)), chars)
      return stringObj
    val isLatin1 = value.forall(_ <= '\u00ff')
    val bytes: Seq[Int] =
      if isLatin1 then value.map(_.toByte.toInt)
      else if utf16BigEndian then value.flatMap(c => Seq((c >> 8).toByte.toInt, c.toByte.toInt))
      else value.flatMap(c => Seq(c.toByte.toInt, (c >> 8).toByte.toInt))
    val stringArray = arrayOps.makeArray(site)(arrayAlloc(site), defaultValue(ByteType), ArrayType(ByteType), i32ops.integerLit(bytes.length))
    bytes.zipWithIndex.foreach: (b, index) =>
      arrayOps.set(site)(stringArray, i32ops.integerLit(index), i32ops.integerLit(b))
    val stringObj = createObject(ClassType.String)
    objectOps.setField(site, stringCF)(stringObj, FieldIdent.StringValue, stringArray)
    objectOps.setField(site, stringCF)(stringObj, FieldIdent.StringCoder, i32ops.integerLit(if isLatin1 then 0 else 1))
    stringObj

  // constructs the instance fields for an object allocation, initialized with their default values.
  // note that ConstantValue attributes are ignored for instance fields (JVM spec §4.7.2)
  def buildFieldSeq(fields: Seq[Field])(using site: Site): Seq[(V, Site, FieldIdent)] = fields.map: field =>
    val ident = FieldIdent(field.classFile.thisType, field.name, field.fieldType)
    val fieldSite = Site.FieldInitialization(site, ident)
    (defaultValue(field.fieldType), fieldSite, ident)

  // helper function for all if instructions
  private def handleIfInst(predicate: V => V, target: Int): Unit =
    val v = stack.popOrAbort()
    val flag = predicate(v)
    branchOpsUnit.boolBranch(flag) {
      jump(target)
    } {}

  // jumps to the target of the first case whose key equals the value, or to the default target
  private def handleSwitch(v: V, cases: List[(Int, Int)], defaultTarget: Int): Nothing = cases match
    case Nil => jump(defaultTarget)
    case (key, target) :: rest =>
      branchOpsUnit.boolBranch(eqOps.equ(v, i32ops.integerLit(key))) {
        jump(target)
      } {
        handleSwitch(v, rest, defaultTarget)
      }
      throw IllegalStateException("unreachable: both branches of a switch case jump")

  // helper function for if<cond> instructions
  // issues a jump to target iff the comparison is successful
  private def handleIfCondInst(cmpOp: (V, V) => V, target: Int): Unit =
    handleIfInst(cmpOp(_, i32ops.integerLit(0)), target)

  // helper function for if_icmp<cond> and if_acmp<cond> instructions
  // issues a jump to target iff the comparison is successful
  private def handleIfCmpInst(cmpOp: (V, V) => V, target: Int): Unit =
    val v2 = stack.popOrAbort()
    handleIfInst(cmpOp(_, v2), target)

  private def getStaticFieldAddr(caller: ClassType, mth: Method, ident: FieldIdent)(using Fixed, Site): Addr =
    val resolvedField = resolveField(ident, caller)
    // only the class that declares the field is initialized (JVM spec §5.5)
    staticFieldAddr(mth, resolvedField)

  // the address of a static field, initializing its class first
  def staticFieldAddr(mth: Method, field: Field)(using Fixed, Site): Addr =
    ensureInitialization(mth)(field.classFile.thisType)
    staticFieldTable.get((), field.getIdent).option(fail(BytecodeFailure.FieldNotFound, field.toJava))(identity)

  // reads and writes a static field like getstatic and putstatic (without resolution and access control)
  def readStaticField(mth: Method, field: Field)(using Fixed, Site): V =
    if !requiresInitialization(field.classFile.thisType) then staticFieldOfUninitializedClass(field)
    else store.readOrElse(staticFieldAddr(mth, field), fail(BytecodeFailure.UnboundStaticVar, field.name))

  def writeStaticField(mth: Method, field: Field, v: V)(using Fixed, Site): Unit =
    if requiresInitialization(field.classFile.thisType) then
      store.write(staticFieldAddr(mth, field), narrowToFieldType(v, field.fieldType))

  enum AbortEval extends FailureKind:
    // abort eval due to System.exit
    case Exit(v: V)
    // native method encountered
    case Native(m: Method)

  // throws an exception of the given class (used for exceptions raised by the JVM itself).
  // the exception object is allocated without running a constructor, we only initialize the fields
  // of java.lang.Throwable that would otherwise be inconsistent.
  private implicit def throwClass(c: ClassType)(using site: Site): Nothing =
    throwObject(createThrowable(c, None), currentPC)

  def throwClassWithMessage(c: ClassType, message: String)(using site: Site): Nothing =
    throwObject(createThrowable(c, Some(message)), currentPC)

  // the pc of the instruction that is currently executed
  def currentPC(using site: Site): Int = site match
    case Site.Instruction(_, pc) => pc
    case _ => frame.data

  def createThrowable(c: ClassType, message: Option[String])(using site: Site): V =
    val exc = createObject(c)
    val throwableCF = getClassFile(ClassType.Throwable)
    // Throwable.cause == this means that the cause has not been initialized yet
    objectOps.setField(site, throwableCF)(exc, FieldIdent.ThrowableCause, exc)
    message.foreach: msg =>
      objectOps.setField(site, throwableCF)(exc, FieldIdent.ThrowableDetailMessage, makeStringObj(msg))
    exc

  // used by the operations of the interpreters (e.g., objectOps) to raise exceptions of the JVM
  given throwClass: ThrowClass = site => classType =>
    throwClass(classType)(using site)
