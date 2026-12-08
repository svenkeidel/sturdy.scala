package sturdy.language.bytecode.abstractions

// The prefix/suffix abstraction of strings, used by the constant analysis for the strings that the program computes
// (concatenations, string builders, conversions of numbers, ...; see analyses.AbstractJDKModels). An abstract string
// is either a string that is known exactly, or the set of strings that start with a prefix and end with a suffix.
// The prefix and the suffix may overlap in a concrete string: Affix("ab", "bc") describes "abc" and "abxbc".
// Affix("", "") describes all strings.
//
// A reference may point to several computed strings (at most MaxComputedStrings, see analyses.AbstractInterpreter), whose
// patterns form a set of patterns of which none subsumes another (normalize).
//
// Joins keep the longest common prefix and the longest common suffix. Ascending chains are finite: an exact string
// can only become an affix, and the prefix and suffix of an affix only become shorter. Concatenations in loops (e.g.,
// `s = s + "a"`) therefore stabilize after a few iterations. The strings are truncated to MaxLength characters, so
// that strings that grow in a loop do not grow without bound before they are joined.
enum StringPattern:
  // exactly this string
  case Exact(value: String)
  // the strings that start with the prefix and end with the suffix
  case Affix(start: String, end: String)

  import StringPattern.*

  def prefix: String = this match
    case Exact(s) => s
    case Affix(p, _) => p

  def suffix: String = this match
    case Exact(s) => s
    case Affix(_, s) => s

  def exact: Option[String] = this match
    case Exact(s) => Some(s)
    case _ => None

  def isTop: Boolean = this == Top

  // the length of the shortest string that the pattern describes
  def minLength: Int = this match
    case Exact(s) => s.length
    case Affix(p, s) => p.length max s.length

  // whether the pattern describes the concrete string
  def contains(s: String): Boolean = this match
    case Exact(v) => v == s
    case Affix(p, x) => s.startsWith(p) && s.endsWith(x)

  // whether every string that this pattern describes is described by that pattern (this ⊑ that)
  def subsumedBy(that: StringPattern): Boolean = (this, that) match
    case (Exact(a), _) => that.contains(a)
    case (Affix(_, _), Exact(_)) => false
    case (Affix(p1, s1), Affix(p2, s2)) => p1.startsWith(p2) && s1.endsWith(s2)

  // the least upper bound
  def join(that: StringPattern): StringPattern = (this, that) match
    case (Exact(a), Exact(b)) if a == b => this
    case _ if this.subsumedBy(that) => that
    case _ if that.subsumedBy(this) => this
    case _ => Affix(commonPrefix(prefix, that.prefix), commonSuffix(suffix, that.suffix))

  // the concatenation of the strings of the two patterns
  def concat(that: StringPattern): StringPattern = (this, that) match
    case (Exact(a), Exact(b)) => exactly(a + b)
    case (Exact(a), Affix(p, s)) => affix(a + p, s)
    case (Affix(p, s), Exact(b)) => affix(p, s + b)
    case (Affix(p, _), Affix(_, s)) => affix(p, s)

  // whether the patterns describe no common string: then strings of the two patterns are never equal
  def disjoint(that: StringPattern): Boolean = (this, that) match
    case (Exact(a), _) => !that.contains(a)
    case (_, Exact(b)) => !this.contains(b)
    case (Affix(p1, s1), Affix(p2, s2)) =>
      // with compatible prefixes and suffixes, the longer prefix followed by the longer suffix is in both
      !(p1.startsWith(p2) || p2.startsWith(p1)) || !(s1.endsWith(s2) || s2.endsWith(s1))

  // whether the strings of the pattern start with the string: Some(true) or Some(false) if decided
  def startsWith(s: String): Option[Boolean] = this match
    case Exact(v) => Some(v.startsWith(s))
    case Affix(p, _) =>
      if p.startsWith(s) then Some(true)
      else if !s.startsWith(p) then Some(false)
      else None

  // whether the strings of the pattern end with the string: Some(true) or Some(false) if decided
  def endsWith(s: String): Option[Boolean] = this match
    case Exact(v) => Some(v.endsWith(s))
    case Affix(_, x) =>
      if x.endsWith(s) then Some(true)
      else if !s.endsWith(x) then Some(false)
      else None

  // the substrings from begin (to the end), if the index is within the shortest string; None otherwise
  def dropPrefix(begin: Int): Option[StringPattern] =
    if begin < 0 || begin > minLength then None
    else this match
      case Exact(v) => Some(Exact(v.substring(begin)))
      // the rest of a string ends with the part of the suffix that is not dropped
      case Affix(p, s) => Some(affix(p.substring(begin min p.length), s.substring(begin min s.length)))

  override def toString: String = this match
    case Exact(s) => "\"" + s + "\""
    case Affix(p, s) => "\"" + p + "\"…\"" + s + "\""

object StringPattern:
  // the longest prefixes, suffixes and exact strings that the patterns keep
  val MaxLength = 512

  val Top: StringPattern = Affix("", "")

  def exactly(s: String): StringPattern =
    if s.length <= MaxLength then Exact(s) else affix(s, s)

  def affix(prefix: String, suffix: String): StringPattern =
    Affix(prefix.take(MaxLength), suffix.takeRight(MaxLength))

  def commonPrefix(a: String, b: String): String =
    var i = 0
    while i < a.length && i < b.length && a(i) == b(i) do i += 1
    a.substring(0, i)

  def commonSuffix(a: String, b: String): String =
    var i = 0
    while i < a.length && i < b.length && a(a.length - 1 - i) == b(b.length - 1 - i) do i += 1
    a.substring(a.length - i)

  def joinAll(patterns: Iterable[StringPattern]): Option[StringPattern] = patterns.reduceOption(_.join(_))

  // the patterns without the ones that another pattern subsumes; more than max patterns are joined into one. A set of
  // patterns only grows along finite chains: a pattern is only replaced by one that subsumes it, and the join of the
  // patterns of a set that grows beyond max subsumes the previous join.
  def normalize(patterns: Seq[StringPattern], max: Int): Seq[StringPattern] =
    val distinct = patterns.distinct
    val maximal = distinct.filter(p => !distinct.exists(q => q != p && p.subsumedBy(q)))
    if maximal.size <= max then maximal else Seq(maximal.reduce(_.join(_)))
