package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL

// The interface of the models of the reflection API (java.lang.Class, java.lang.reflect) and of boxing, shared by the
// concrete interpreter (ReflectionModel) and the constant analysis (analyses.ReflectionModel), in the style of JDKModels:
// one operation for each modeled JDK method, whose default (None) means that the method has its own semantics in the
// instance. The concrete interpreter models the natives of the reflection API (Class.forName0, Array.newArray, ...)
// and the methods whose JDK implementations need the VM (reflection data, generated method accessors), and executes
// the bytecode of the other methods, e.g., Class.forName and Integer.valueOf. The analysis does not analyze the JDK,
// so it models the methods that the program calls, e.g., Class.forName, but not the natives that they call.
//
// Overloads that only differ in the accessed primitive type (Field.getInt, Field.getLong, ..., Array.setInt, ...,
// Integer.valueOf, Long.valueOf, ...) share an operation with the type as a parameter. A method that
// java.lang.reflect.Method, Constructor and Field implement for an interface or a superclass (Member.getName,
// AccessibleObject.setAccessible, Executable.getParameterCount, ...) has one operation for all of them.
abstract class ReflectionModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Object

  def objectGetClass(obj: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Class: names and properties

  def classForName(name: V)(using Site, Fixed): Option[V] = None
  def classForName(name: V, initialize: V, loader: V)(using Site, Fixed): Option[V] = None
  def classForName0(name: V, initialize: V, loader: V)(using Site, Fixed): Option[V] = None
  def classForName0(name: V, initialize: V, loader: V, caller: V)(using Site, Fixed): Option[V] = None
  // the natives of the class loaders that find classes by their binary names (null if there is none): the class of
  // the boot loader (ClassLoader.findBootstrapClass), and the class that a loader has loaded (findLoadedClass0)
  def classLoaderFindBootstrapClass(name: V)(using Site, Fixed): Option[V] = None
  def classLoaderFindLoadedClass0(loader: V, name: V)(using Site, Fixed): Option[V] = None
  // ClassLoader.loadClass(String): the class of the name, loaded by the loader or its parents, not initialized
  def classLoaderLoadClass(loader: V, name: V)(using Site, Fixed): Option[V] = None
  // the protection domain of a class (AccessController.getProtectionDomain, as Class.getProtectionDomain0)
  def accessControllerGetProtectionDomain(cls: V)(using Site, Fixed): Option[V] = None
  def classGetPrimitiveClass(name: V)(using Site, Fixed): Option[V] = None
  def classDesiredAssertionStatus0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetName(cls: V)(using Site, Fixed): Option[V] = None
  // Class.getClassLoader: the loader that defined the class
  def classGetClassLoader(cls: V)(using Site, Fixed): Option[V] = None
  // Thread.getContextClassLoader and ClassLoader.getSystemClassLoader
  def threadGetContextClassLoader(thread: V)(using Site, Fixed): Option[V] = None
  def classLoaderGetSystemClassLoader()(using Site, Fixed): Option[V] = None
  def classInitClassName(cls: V)(using Site, Fixed): Option[V] = None
  def classGetSimpleName(cls: V)(using Site, Fixed): Option[V] = None
  def classIsArray(cls: V)(using Site, Fixed): Option[V] = None
  def classIsPrimitive(cls: V)(using Site, Fixed): Option[V] = None
  def classIsInterface(cls: V)(using Site, Fixed): Option[V] = None
  def classIsEnum(cls: V)(using Site, Fixed): Option[V] = None
  def classIsHidden(cls: V)(using Site, Fixed): Option[V] = None
  def classIsInstance(cls: V, obj: V)(using Site, Fixed): Option[V] = None
  def classIsAssignableFrom(cls: V, other: V)(using Site, Fixed): Option[V] = None
  def classCast(cls: V, obj: V)(using Site, Fixed): Option[V] = None
  def classGetModifiers(cls: V)(using Site, Fixed): Option[V] = None
  def classGetSuperclass(cls: V)(using Site, Fixed): Option[V] = None
  def classGetInterfaces(cls: V)(using Site, Fixed): Option[V] = None
  def classGetComponentType(cls: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredClasses(cls: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaringClass0(cls: V)(using Site, Fixed): Option[V] = None
  // the simple name of a member or local class (inner name of its InnerClasses entry), null for other classes
  def classGetSimpleBinaryName0(cls: V)(using Site, Fixed): Option[V] = None
  // the version of the class file (minor << 16 | major), that of the JDK for primitive types
  def classGetClassFileVersion0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetEnclosingMethod0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetEnumConstantsShared(cls: V)(using Site, Fixed): Option[V] = None
  // Class.getEnumConstants: a copy of the constants of the enum (null if the class is no enum)
  def classGetEnumConstants(cls: V)(using Site, Fixed): Option[V] = None
  def classNewInstance(cls: V)(using Site, Fixed): Option[V] = None
  def classGetNestHost0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetPermittedSubclasses0(cls: V)(using Site, Fixed): Option[V] = None
  def classIsRecord0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetRecordComponents0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetInterfaces0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetProtectionDomain0(cls: V)(using Site, Fixed): Option[V] = None
  def classGetGenericSignature0(cls: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // annotations: the VM passes the attributes that hold the annotations (RuntimeVisibleAnnotations, ...) to the JDK
  // as byte arrays in the format of the class file, whose indices refer to the constant pool of the class
  // (jdk.internal.reflect.ConstantPool), which the JDK parses (sun.reflect.annotation.AnnotationParser)

  def classGetRawAnnotations(cls: V)(using Site, Fixed): Option[V] = None
  def classGetRawTypeAnnotations(cls: V)(using Site, Fixed): Option[V] = None
  def classGetConstantPool(cls: V)(using Site, Fixed): Option[V] = None
  def executableGetTypeAnnotationBytes0(executable: V)(using Site, Fixed): Option[V] = None
  def fieldGetTypeAnnotationBytes0(field: V)(using Site, Fixed): Option[V] = None
  // the natives of jdk.internal.reflect.ConstantPool, whose receiver is the ConstantPool object and whose first
  // parameter is the class (constantPoolOop)
  def constantPoolGetSize0(pool: V, cls: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetTagAt0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetIntAt0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetLongAt0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetFloatAt0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetDoubleAt0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None
  def constantPoolGetUTF8At0(pool: V, cls: V, index: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Class: the members

  def classGetDeclaredMethods(cls: V)(using Site, Fixed): Option[V] = None
  def classGetMethods(cls: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredConstructors(cls: V)(using Site, Fixed): Option[V] = None
  def classGetConstructors(cls: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredFields(cls: V)(using Site, Fixed): Option[V] = None
  def classGetFields(cls: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredMethod(cls: V, name: V, parameterTypes: V)(using Site, Fixed): Option[V] = None
  def classGetMethod(cls: V, name: V, parameterTypes: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredConstructor(cls: V, parameterTypes: V)(using Site, Fixed): Option[V] = None
  def classGetConstructor(cls: V, parameterTypes: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredField(cls: V, name: V)(using Site, Fixed): Option[V] = None
  def classGetField(cls: V, name: V)(using Site, Fixed): Option[V] = None
  // the natives of the JDK's implementations of getDeclaredMethods and getDeclaredConstructors (with publicOnly)
  def classGetDeclaredMethods0(cls: V, publicOnly: V)(using Site, Fixed): Option[V] = None
  def classGetDeclaredConstructors0(cls: V, publicOnly: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // jdk.internal.reflect.Reflection

  def reflectionGetCallerClass()(using Site, Fixed): Option[V] = None
  // the access flags of the class file (unlike Class.getModifiers, not those of the InnerClasses attribute)
  def reflectionGetClassAccessFlags(cls: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.reflect.Proxy: the JDK generates the class of a proxy and defines it in a dynamic module, which the
  // interpreters do not support. The methods of a proxy call the invocation handler (InvocationHandler.invoke). The
  // JDK creates proxies for annotations (AnnotationParser.annotationForMap).

  def proxyNewProxyInstance(loader: V, interfaces: V, handler: V)(using Site, Fixed): Option[V] = None
  def proxyIsProxyClass(cls: V)(using Site, Fixed): Option[V] = None
  def proxyGetProxyClass(loader: V, interfaces: V)(using Site, Fixed): Option[V] = None
  def proxyGetInvocationHandler(proxy: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.reflect.Method, Constructor and Field

  // AccessibleObject.setAccessible(boolean) and its overrides in Method, Constructor and Field
  def accessibleObjectSetAccessible(obj: V, flag: V)(using Site, Fixed): Option[V] = None
  // AccessibleObject.setAccessible(AccessibleObject[], boolean)
  def accessibleObjectSetAccessibleAll(objs: V, flag: V)(using Site, Fixed): Option[V] = None
  def accessibleObjectTrySetAccessible(obj: V)(using Site, Fixed): Option[V] = None
  // Member.getName, getDeclaringClass and getModifiers (Method, Constructor and Field)
  def memberGetName(member: V)(using Site, Fixed): Option[V] = None
  def memberGetDeclaringClass(member: V)(using Site, Fixed): Option[V] = None
  def memberGetModifiers(member: V)(using Site, Fixed): Option[V] = None
  // Executable.getParameterCount (Method and Constructor)
  def executableGetParameterCount(executable: V)(using Site, Fixed): Option[V] = None
  // the parameters of the MethodParameters attribute (Method and Constructor), null without the attribute
  def executableGetParameters0(executable: V)(using Site, Fixed): Option[V] = None
  def methodGetReturnType(method: V)(using Site, Fixed): Option[V] = None
  def methodInvoke(method: V, obj: V, args: V)(using Site, Fixed): Option[V] = None
  def constructorNewInstance(ctor: V, args: V)(using Site, Fixed): Option[V] = None
  def fieldGetType(field: V)(using Site, Fixed): Option[V] = None
  def fieldGet(field: V, obj: V)(using Site, Fixed): Option[V] = None
  def fieldSet(field: V, obj: V, value: V)(using Site, Fixed): Option[V] = None
  // Field.getBoolean, getByte, ..., getDouble, with the primitive type of the result
  def fieldGetPrimitive(field: V, obj: V, as: BaseType)(using Site, Fixed): Option[V] = None
  // Field.setBoolean, setByte, ..., setDouble, with the primitive type of the value
  def fieldSetPrimitive(field: V, obj: V, value: V, as: BaseType)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.reflect.Array

  def arrayNewInstance(componentType: V, length: V)(using Site, Fixed): Option[V] = None
  def arrayNewArray(componentType: V, length: V)(using Site, Fixed): Option[V] = None
  def arrayMultiNewArray(componentType: V, dimensions: V)(using Site, Fixed): Option[V] = None
  def arrayGetLength(array: V)(using Site, Fixed): Option[V] = None
  def arrayGet(array: V, index: V)(using Site, Fixed): Option[V] = None
  def arraySet(array: V, index: V, value: V)(using Site, Fixed): Option[V] = None
  // Array.getBoolean, getByte, ..., getDouble, with the primitive type of the result
  def arrayGetPrimitive(array: V, index: V, as: BaseType)(using Site, Fixed): Option[V] = None
  // Array.setBoolean, setByte, ..., setDouble, with the primitive type of the value
  def arraySetPrimitive(array: V, index: V, value: V, as: BaseType)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // boxing: the wrapper classes of the primitive types (Boolean, Character, Byte, ..., Double)

  // Boolean.valueOf(boolean), Character.valueOf(char), ..., Double.valueOf(double), with the primitive type
  def wrapperValueOf(value: V, t: BaseType)(using Site, Fixed): Option[V] = None
  // the methods booleanValue, charValue, byteValue, ..., doubleValue of the wrapper classes, with the primitive type
  // of the result
  def wrapperPrimitiveValue(wrapper: V, as: BaseType)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // the methods of the JDK, by their declaring class, name and descriptor

  private val Class = "java/lang/Class"
  private val Method = "java/lang/reflect/Method"
  private val Constructor = "java/lang/reflect/Constructor"
  private val Field = "java/lang/reflect/Field"
  private val AccessibleObject = "java/lang/reflect/AccessibleObject"
  private val Array = "java/lang/reflect/Array"
  private val Executable = "java/lang/reflect/Executable"
  private val ConstantPool = "jdk/internal/reflect/ConstantPool"
  private val ClsArr = s"[$Cls"
  private val MethodD = "Ljava/lang/reflect/Method;"
  private val ConstructorD = "Ljava/lang/reflect/Constructor;"
  private val FieldD = "Ljava/lang/reflect/Field;"

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"java/lang/Object.getClass()$Cls")(a => objectGetClass(a(0))),

    op(s"$Class.forName($Str)$Cls")(a => classForName(a(0))),
    op(s"$Class.forName(${Str}ZLjava/lang/ClassLoader;)$Cls")(a => classForName(a(0), a(1), a(2))),
    op(s"$Class.forName0(${Str}ZLjava/lang/ClassLoader;)$Cls")(a => classForName0(a(0), a(1), a(2))),
    op(s"$Class.forName0(${Str}ZLjava/lang/ClassLoader;$Cls)$Cls")(a => classForName0(a(0), a(1), a(2), a(3))),
    op(s"java/lang/ClassLoader.findBootstrapClass($Str)$Cls")(a => classLoaderFindBootstrapClass(a(0))),
    op(s"java/lang/ClassLoader.findLoadedClass0($Str)$Cls")(a => classLoaderFindLoadedClass0(a(0), a(1))),
    op(s"java/lang/ClassLoader.loadClass($Str)$Cls")(a => classLoaderLoadClass(a(0), a(1))),
    op(s"java/security/AccessController.getProtectionDomain($Cls)Ljava/security/ProtectionDomain;")(a => accessControllerGetProtectionDomain(a(0))),
    op(s"$Class.getPrimitiveClass($Str)$Cls")(a => classGetPrimitiveClass(a(0))),
    op(s"$Class.desiredAssertionStatus0($Cls)Z")(a => classDesiredAssertionStatus0(a(0))),
    op(s"$Class.getName()$Str")(a => classGetName(a(0))),
    op(s"$Class.getClassLoader()Ljava/lang/ClassLoader;")(a => classGetClassLoader(a(0))),
    op(s"java/lang/Thread.getContextClassLoader()Ljava/lang/ClassLoader;")(a => threadGetContextClassLoader(a(0))),
    op(s"java/lang/ClassLoader.getSystemClassLoader()Ljava/lang/ClassLoader;")(_ => classLoaderGetSystemClassLoader()),
    op(s"$Class.initClassName()$Str")(a => classInitClassName(a(0))),
    op(s"$Class.getSimpleName()$Str")(a => classGetSimpleName(a(0))),
    op(s"$Class.isArray()Z")(a => classIsArray(a(0))),
    op(s"$Class.isPrimitive()Z")(a => classIsPrimitive(a(0))),
    op(s"$Class.isInterface()Z")(a => classIsInterface(a(0))),
    op(s"$Class.isEnum()Z")(a => classIsEnum(a(0))),
    op(s"$Class.isHidden()Z")(a => classIsHidden(a(0))),
    op(s"$Class.isInstance($Obj)Z")(a => classIsInstance(a(0), a(1))),
    op(s"$Class.isAssignableFrom($Cls)Z")(a => classIsAssignableFrom(a(0), a(1))),
    op(s"$Class.cast($Obj)$Obj")(a => classCast(a(0), a(1))),
    op(s"$Class.getModifiers()I")(a => classGetModifiers(a(0))),
    op(s"$Class.getSuperclass()$Cls")(a => classGetSuperclass(a(0))),
    op(s"$Class.getInterfaces()$ClsArr")(a => classGetInterfaces(a(0))),
    op(s"$Class.getComponentType()$Cls")(a => classGetComponentType(a(0))),
    op(s"$Class.getDeclaredClasses()$ClsArr")(a => classGetDeclaredClasses(a(0))),
    op(s"$Class.getDeclaringClass0()$Cls")(a => classGetDeclaringClass0(a(0))),
    op(s"$Class.getSimpleBinaryName0()$Str")(a => classGetSimpleBinaryName0(a(0))),
    op(s"$Class.getClassFileVersion0()I")(a => classGetClassFileVersion0(a(0))),
    op(s"$Class.getEnclosingMethod0()[$Obj")(a => classGetEnclosingMethod0(a(0))),
    op(s"$Class.getEnumConstantsShared()[$Obj")(a => classGetEnumConstantsShared(a(0))),
    op(s"$Class.getEnumConstants()[$Obj")(a => classGetEnumConstants(a(0))),
    op(s"$Class.newInstance()$Obj")(a => classNewInstance(a(0))),
    op(s"$Class.getNestHost0()$Cls")(a => classGetNestHost0(a(0))),
    op(s"$Class.getPermittedSubclasses0()$ClsArr")(a => classGetPermittedSubclasses0(a(0))),
    op(s"$Class.isRecord0()Z")(a => classIsRecord0(a(0))),
    op(s"$Class.getRecordComponents0()[Ljava/lang/reflect/RecordComponent;")(a => classGetRecordComponents0(a(0))),
    op(s"$Class.getInterfaces0()$ClsArr")(a => classGetInterfaces0(a(0))),
    op(s"$Class.getProtectionDomain0()Ljava/security/ProtectionDomain;")(a => classGetProtectionDomain0(a(0))),
    op(s"$Class.getGenericSignature0()$Str")(a => classGetGenericSignature0(a(0))),

    op(s"$Class.getRawAnnotations()[B")(a => classGetRawAnnotations(a(0))),
    op(s"$Class.getRawTypeAnnotations()[B")(a => classGetRawTypeAnnotations(a(0))),
    op(s"$Class.getConstantPool()L$ConstantPool;")(a => classGetConstantPool(a(0))),
    op(s"$Executable.getTypeAnnotationBytes0()[B")(a => executableGetTypeAnnotationBytes0(a(0))),
    op(s"$Field.getTypeAnnotationBytes0()[B")(a => fieldGetTypeAnnotationBytes0(a(0))),
    op(s"$ConstantPool.getSize0($Obj)I")(a => constantPoolGetSize0(a(0), a(1))),
    op(s"$ConstantPool.getTagAt0(${Obj}I)B")(a => constantPoolGetTagAt0(a(0), a(1), a(2))),
    op(s"$ConstantPool.getIntAt0(${Obj}I)I")(a => constantPoolGetIntAt0(a(0), a(1), a(2))),
    op(s"$ConstantPool.getLongAt0(${Obj}I)J")(a => constantPoolGetLongAt0(a(0), a(1), a(2))),
    op(s"$ConstantPool.getFloatAt0(${Obj}I)F")(a => constantPoolGetFloatAt0(a(0), a(1), a(2))),
    op(s"$ConstantPool.getDoubleAt0(${Obj}I)D")(a => constantPoolGetDoubleAt0(a(0), a(1), a(2))),
    op(s"$ConstantPool.getUTF8At0(${Obj}I)$Str")(a => constantPoolGetUTF8At0(a(0), a(1), a(2))),

    op(s"$Class.getDeclaredMethods()[$MethodD")(a => classGetDeclaredMethods(a(0))),
    op(s"$Class.getMethods()[$MethodD")(a => classGetMethods(a(0))),
    op(s"$Class.getDeclaredConstructors()[$ConstructorD")(a => classGetDeclaredConstructors(a(0))),
    op(s"$Class.getConstructors()[$ConstructorD")(a => classGetConstructors(a(0))),
    op(s"$Class.getDeclaredFields()[$FieldD")(a => classGetDeclaredFields(a(0))),
    op(s"$Class.getFields()[$FieldD")(a => classGetFields(a(0))),
    op(s"$Class.getDeclaredMethod($Str$ClsArr)$MethodD")(a => classGetDeclaredMethod(a(0), a(1), a(2))),
    op(s"$Class.getMethod($Str$ClsArr)$MethodD")(a => classGetMethod(a(0), a(1), a(2))),
    op(s"$Class.getDeclaredConstructor($ClsArr)$ConstructorD")(a => classGetDeclaredConstructor(a(0), a(1))),
    op(s"$Class.getConstructor($ClsArr)$ConstructorD")(a => classGetConstructor(a(0), a(1))),
    op(s"$Class.getDeclaredField($Str)$FieldD")(a => classGetDeclaredField(a(0), a(1))),
    op(s"$Class.getField($Str)$FieldD")(a => classGetField(a(0), a(1))),
    op(s"$Class.getDeclaredMethods0(Z)[$MethodD")(a => classGetDeclaredMethods0(a(0), a(1))),
    op(s"$Class.getDeclaredConstructors0(Z)[$ConstructorD")(a => classGetDeclaredConstructors0(a(0), a(1))),
    op(s"$Executable.getParameters0()[Ljava/lang/reflect/Parameter;")(a => executableGetParameters0(a(0))),

    op(s"jdk/internal/reflect/Reflection.getCallerClass()$Cls")(_ => reflectionGetCallerClass()),
    op(s"jdk/internal/reflect/Reflection.getClassAccessFlags($Cls)I")(a => reflectionGetClassAccessFlags(a(0))),
    op(s"java/lang/reflect/Proxy.newProxyInstance(Ljava/lang/ClassLoader;[${Cls}Ljava/lang/reflect/InvocationHandler;)$Obj")(a =>
      proxyNewProxyInstance(a(0), a(1), a(2))),
    op(s"java/lang/reflect/Proxy.isProxyClass($Cls)Z")(a => proxyIsProxyClass(a(0))),
    op(s"java/lang/reflect/Proxy.getProxyClass(Ljava/lang/ClassLoader;[$Cls)$Cls")(a => proxyGetProxyClass(a(0), a(1))),
    op(s"java/lang/reflect/Proxy.getInvocationHandler($Obj)Ljava/lang/reflect/InvocationHandler;")(a => proxyGetInvocationHandler(a(0))),

    op(s"$AccessibleObject.setAccessible([Ljava/lang/reflect/AccessibleObject;Z)V")(a => accessibleObjectSetAccessibleAll(a(0), a(1))),
    op(s"$AccessibleObject.trySetAccessible()Z")(a => accessibleObjectTrySetAccessible(a(0))),
    op(s"$Method.getReturnType()$Cls")(a => methodGetReturnType(a(0))),
    op(s"$Method.invoke($Obj[$Obj)$Obj")(a => methodInvoke(a(0), a(1), a(2))),
    op(s"$Constructor.newInstance([$Obj)$Obj")(a => constructorNewInstance(a(0), a(1))),
    op(s"$Field.getType()$Cls")(a => fieldGetType(a(0))),
    op(s"$Field.get($Obj)$Obj")(a => fieldGet(a(0), a(1))),
    op(s"$Field.set($Obj$Obj)V")(a => fieldSet(a(0), a(1), a(2))),

    op(s"$Array.newInstance(${Cls}I)$Obj")(a => arrayNewInstance(a(0), a(1))),
    op(s"$Array.newArray(${Cls}I)$Obj")(a => arrayNewArray(a(0), a(1))),
    op(s"$Array.multiNewArray($Cls[I)$Obj")(a => arrayMultiNewArray(a(0), a(1))),
    op(s"$Array.getLength($Obj)I")(a => arrayGetLength(a(0))),
    op(s"$Array.get(${Obj}I)$Obj")(a => arrayGet(a(0), a(1))),
    op(s"$Array.set(${Obj}I$Obj)V")(a => arraySet(a(0), a(1), a(2))),
  ) ++ Seq(AccessibleObject, Method, Constructor, Field).map(c => op(s"$c.setAccessible(Z)V")(a => accessibleObjectSetAccessible(a(0), a(1))))
    ++ Seq(Method, Constructor, Field).flatMap(c => Seq(
      op(s"$c.getName()$Str")(a => memberGetName(a(0))),
      op(s"$c.getDeclaringClass()$Cls")(a => memberGetDeclaringClass(a(0))),
      op(s"$c.getModifiers()I")(a => memberGetModifiers(a(0)))))
    ++ Seq(Method, Constructor).map(c => op(s"$c.getParameterCount()I")(a => executableGetParameterCount(a(0))))
    ++ accessorTypes.flatMap((suffix, t) => Seq(
      op(s"$Field.get$suffix($Obj)${t.toJVMTypeName}")(a => fieldGetPrimitive(a(0), a(1), t)),
      op(s"$Field.set$suffix($Obj${t.toJVMTypeName})V")(a => fieldSetPrimitive(a(0), a(1), a(2), t)),
      op(s"$Array.get$suffix(${Obj}I)${t.toJVMTypeName}")(a => arrayGetPrimitive(a(0), a(1), t)),
      op(s"$Array.set$suffix(${Obj}I${t.toJVMTypeName})V")(a => arraySetPrimitive(a(0), a(1), a(2), t))))
    ++ ReflectionLookup.wrapperTypes.toSeq.flatMap((bt, wrapper) =>
      op(s"${wrapper.fqn}.valueOf(${bt.toJVMTypeName})L${wrapper.fqn};")(a => wrapperValueOf(a(0), bt)) +:
        primitiveValues(bt).map(t => op(s"${wrapper.fqn}.${t.toJava}Value()${t.toJVMTypeName}")(a => wrapperPrimitiveValue(a(0), t))))

  // the types of the methods xxxValue of the wrapper of a primitive type: the wrappers of numbers implement those of
  // java.lang.Number
  private def primitiveValues(t: BaseType): Seq[BaseType] = t match
    case BooleanType | CharType => Seq(t)
    case _ => Seq(ByteType, ShortType, IntegerType, LongType, FloatType, DoubleType)
