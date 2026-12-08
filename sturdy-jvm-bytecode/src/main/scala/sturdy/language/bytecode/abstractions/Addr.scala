package sturdy.language.bytecode.abstractions

import sturdy.effect.store.ManageableAddr
import sturdy.values.references.{AbstractAddr, PowersetAddr}
import sturdy.values.{Finite, Join}

// type to represent addresses.
// addresses are somewhat typed, but this is currently not enforced through the type system,
// this may change in the future
// variants try to make use of sturdy_core and/or contain what they replace
enum Addr extends ManageableAddr(true) with AbstractAddr[Addr]:
  case Array(site: Site)
  case ArrayElement(site: Site, index: Int)
  case Object(site: Site)
  case Field(site: Site, ident: FieldIdent)
  case Static(ident: FieldIdent)
  // abstract interpreters: the summary of the contents of the collections or maps of the JDK allocated at the site
  // (see analyses.AbstractInterpreter.AbstractCollection and AbstractMap)
  case Contents(site: Site, slot: ContentSlot)

  // implementation without much thought put into it currently
  override def isEmpty: Boolean = false

  override def isStrong: Boolean = false

  override def reduce[A](f: Addr => A)(using Join[A]): A = f(this)

  override def iterator: Iterator[Addr] = Iterator(this)

// the summaries of the contents of a collection (its elements and its comparator) or of a map (its keys, its values
// and its comparator)
enum ContentSlot:
  case Elements, Keys, Values, Comparator

given Finite[Addr] with {}

// we need a powerset of addresses to join them
type AddrSet = PowersetAddr[Addr, Addr]
