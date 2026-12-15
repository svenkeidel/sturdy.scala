package sturdy.language.bytecode

import org.opalj.br.ClassType
import org.opalj.br.analyses.Project

import java.net.URL
import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*

// The service providers that the jars and class directories of the program declare in META-INF/services (the
// provider-configuration files that ServiceLoader reads on the class path): service class -> provider classes. The
// roots are those of the class files of the program (not of the library classes of the project, e.g., the JDK, whose
// providers ServiceLoader finds in the module declarations).
object ServiceProviders:
  private val cache = java.util.Collections.synchronizedMap(java.util.WeakHashMap[Project[URL], Map[ClassType, Seq[ClassType]]]())

  def of(project: Project[URL]): Map[ClassType, Seq[ClassType]] =
    Option(cache.get(project)).getOrElse:
      val providers = compute(project)
      cache.put(project, providers)
      providers

  // the jars and class directories of the class files of the program
  private[bytecode] def roots(project: Project[URL]): Seq[Either[Path, Path]] =
    project.allProjectClassFiles.iterator.flatMap(cf => project.source(cf.thisType).flatMap(root(_, cf.thisType))).toSeq.distinct

  private def compute(project: Project[URL]): Map[ClassType, Seq[ClassType]] =
    val entries = roots(project).flatMap(read)
    entries.groupMap(_._1)(_._2).view.mapValues(_.distinct).toMap

  // the jar or the class directory of a class file
  private def root(url: URL, t: ClassType): Option[Either[Path, Path]] = url.getProtocol match
    case "jar" =>
      val file = url.getPath.takeWhile(_ != '!')
      Some(Left(Paths.get(java.net.URI.create(file))))
    case "file" =>
      val path = Paths.get(url.toURI)
      val depth = t.fqn.count(_ == '/') + 1
      Option(Iterator.iterate(path)(_.getParent).drop(depth).next()).map(Right(_))
    case _ => None

  // the provider-configuration files: one fully qualified class name per line, # starts a comment
  private def parse(service: String, text: String): Seq[(ClassType, ClassType)] =
    text.linesIterator.map(_.takeWhile(_ != '#').trim).filter(_.nonEmpty).toSeq
      .map(p => (ClassType(service.replace('.', '/')), ClassType(p.replace('.', '/'))))

  private def read(root: Either[Path, Path]): Seq[(ClassType, ClassType)] =
    try root match
      case Left(jar) if Files.isRegularFile(jar) =>
        scala.util.Using.resource(java.util.jar.JarFile(jar.toFile)): jf =>
          jf.entries().asScala.filter(e => !e.isDirectory && e.getName.startsWith("META-INF/services/")).toSeq.flatMap: e =>
            val service = e.getName.stripPrefix("META-INF/services/")
            if service.isEmpty || service.contains('/') then Seq()
            else parse(service, String(jf.getInputStream(e).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
      case Right(dir) =>
        val services = dir.resolve("META-INF/services")
        if !Files.isDirectory(services) then Seq()
        else scala.util.Using.resource(Files.list(services))(_.iterator.asScala.toSeq).filter(Files.isRegularFile(_)).flatMap: f =>
          parse(f.getFileName.toString, Files.readString(f))
      case _ => Seq()
    catch case _: java.io.IOException => Seq()

// The resources of the program: the files in the jars and class directories of its class files (the resources that
// the class loader of the application finds on the class path, e.g., with ClassLoader.getResourceAsStream). The
// resources of the JDK are not included.
object ProjectResources:
  private val cache = java.util.Collections.synchronizedMap(java.util.WeakHashMap[Project[URL], Seq[Either[Path, Path]]]())

  // the content of the resource with the name (a path relative to the roots, without a leading /), of the first root
  // that has it
  def read(project: Project[URL], name: String): Option[Array[Byte]] =
    val roots = rootsOf(project)
    if name.isEmpty || name.startsWith("/") || name.split('/').contains("..") then None
    else roots.iterator.flatMap(readFrom(_, name)).nextOption()

  private def rootsOf(project: Project[URL]): Seq[Either[Path, Path]] =
    Option(cache.get(project)).getOrElse:
      val r = ServiceProviders.roots(project)
      cache.put(project, r)
      r

  // the URL of the resource (file: in a class directory, jar:file: in a jar), as the class loader of the application
  // returns it
  def url(project: Project[URL], name: String): Option[String] =
    if name.isEmpty || name.startsWith("/") || name.split('/').contains("..") then None
    else rootsOf(project).iterator.flatMap(root => readFrom(root, name).map(_ => root match
      case Left(jar) => s"jar:${jar.toUri}!/$name"
      case Right(dir) => dir.resolve(name).toUri.toString)).nextOption()

  // the name of the resource of the URL (see url)
  def nameOf(project: Project[URL], url: String): Option[String] =
    try
      if url.startsWith("jar:") then
        val inner = url.drop(4)
        val sep = inner.indexOf("!/")
        if sep < 0 then None
        else
          val jarPath = Paths.get(java.net.URI.create(inner.take(sep))).toAbsolutePath.normalize
          val name = inner.drop(sep + 2)
          rootsOf(project).collectFirst { case Left(jar) if jar.toAbsolutePath.normalize == jarPath => name }
            .filter(n => read(project, n).isDefined)
      else if url.startsWith("file:") then
        val file = Paths.get(java.net.URI.create(url)).toAbsolutePath.normalize
        rootsOf(project).iterator.collect { case Right(dir) => dir.toAbsolutePath.normalize }
          .filter(file.startsWith).map(d => d.relativize(file).iterator.asScala.mkString("/"))
          .find(n => read(project, n).isDefined)
      else None
    catch case _: IllegalArgumentException => None

  private def readFrom(root: Either[Path, Path], name: String): Option[Array[Byte]] =
    try root match
      case Left(jar) if Files.isRegularFile(jar) =>
        scala.util.Using.resource(java.util.jar.JarFile(jar.toFile)): jf =>
          Option(jf.getJarEntry(name)).filter(!_.isDirectory).map(e => jf.getInputStream(e).readAllBytes())
      case Right(dir) =>
        val f = dir.resolve(name)
        Option.when(Files.isRegularFile(f))(Files.readAllBytes(f))
      case _ => None
    catch case _: java.io.IOException => None

  // the name of a resource that Class.getResourceAsStream looks up: an absolute name without the leading /, or the
  // name relative to the package of the class
  def nameRelativeTo(cls: ClassType, name: String): String =
    if name.startsWith("/") then name.drop(1)
    else
      val pkg = cls.packageName
      if pkg.isEmpty then name else s"$pkg/$name"
