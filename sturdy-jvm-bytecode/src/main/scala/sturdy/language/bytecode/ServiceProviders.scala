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

  private def compute(project: Project[URL]): Map[ClassType, Seq[ClassType]] =
    val roots = project.allProjectClassFiles.iterator.flatMap(cf => project.source(cf.thisType).flatMap(root(_, cf.thisType))).toSeq.distinct
    val entries = roots.flatMap(read)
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
