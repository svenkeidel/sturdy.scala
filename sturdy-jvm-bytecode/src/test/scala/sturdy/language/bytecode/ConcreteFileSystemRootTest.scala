package sturdy.language.bytecode

import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.concrete.ConcreteFileSystemRoot

import java.nio.file.{Files, Path, Paths}

// The paths of the program's file system in the concrete interpreter (ConcreteFileSystemRoot); the natives that use
// them are tested by JDKModelsTest (the targets that write files into java.io.tmpdir).
class ConcreteFileSystemRootTest extends AnyFunSuite:
  private val javaHome = Paths.get(System.getProperty("java.home"))

  private def withRoot(workingDirectory: String = "/")(test: (ConcreteFileSystemRoot, Path) => Unit): Unit =
    val dir = Files.createTempDirectory("sturdy-fs-test-")
    try test(ConcreteFileSystemRoot(Some(dir), workingDirectory, Seq(javaHome), Seq("/tmp")), dir.toRealPath())
    finally ConcreteFileSystemRoot.deleteRecursively(dir)

  test("absolute and relative paths are in the root"):
    withRoot("/work"): (root, dir) =>
      assert(root.host("/a/b") == dir.resolve("a/b"))
      assert(root.host("a/b") == dir.resolve("work/a/b"))
      assert(root.host("d:/x") == dir.resolve("work/d:/x"))
      assert(root.host("/") == dir)

  test("paths cannot leave the root"):
    withRoot("/work"): (root, dir) =>
      assert(root.host("../../../etc/passwd") == dir.resolve("etc/passwd"))
      assert(root.host("/../etc") == dir.resolve("etc"))

  test("the root contains the working directory, java.io.tmpdir and the parents of the read-only directories"):
    withRoot("/work"): (root, dir) =>
      root.directory
      assert(Files.isDirectory(dir.resolve("work")))
      assert(Files.isDirectory(dir.resolve("tmp")))
      assert(Files.isDirectory(dir.resolve("dev")))
      assert(Files.isDirectory(dir.resolve(Paths.get("/").relativize(javaHome.getParent).toString)))

  test("paths of the host map back to paths of the program"):
    withRoot("/work"): (root, dir) =>
      assert(root.program(dir.resolve("work/a")) == Paths.get("/work/a"))
      assert(root.program(dir) == Paths.get("/"))
      assert(root.program(javaHome) == javaHome)

  test("read-only directories and devices are at their own paths"):
    withRoot(): (root, dir) =>
      val release = javaHome.resolve("release").toString
      assert(root.host(release) == Paths.get(release))
      assert(!root.writable(root.host(release)))
      assert(!root.changeable(root.host(release)))
      assert(root.host("/dev/null") == Paths.get("/dev/null"))
      assert(root.writable(root.host("/dev/null")))
      assert(!root.changeable(root.host("/dev/null")))
      assert(root.host("/dev/sda") == dir.resolve("dev/sda"))

  test("files in the root are writable and changeable"):
    withRoot(): (root, _) =>
      assert(root.writable(root.host("/tmp/f")))
      assert(root.changeable(root.host("/tmp/f")))
      assert(!root.changeable(root.host("")))

  test("absolute targets of symbolic links are in the root"):
    withRoot(): (root, dir) =>
      assert(root.hostTarget("/etc") == dir.resolve("etc"))
      assert(root.hostTarget("../x") == Paths.get("../x"))
      assert(root.programTarget(dir.resolve("etc")) == Paths.get("/etc"))
