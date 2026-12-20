package nl.gn0s1s.isbn

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.*

class IsbnPropertiesSuite extends ScalaCheckSuite {
  // Independent reference implementations of the check digit algorithms.
  private def isbn13CheckDigit(first12: String): Char = {
    val sum = first12.map(_.asDigit).zipWithIndex.map { case (d, i) => if (i % 2 == 0) d else 3 * d }.sum
    ('0' + (10 - sum % 10) % 10).toChar
  }

  private def isbn10CheckDigit(first9: String): Char = {
    val sum = first9.map(_.asDigit).zipWithIndex.map { case (d, i) => d * (10 - i) }.sum
    (11 - sum % 11) % 11 match {
      case 10 => 'X'
      case d  => ('0' + d).toChar
    }
  }

  private def digits(n: Int): Gen[String] = Gen.listOfN(n, Gen.numChar).map(_.mkString)

  private def genIsbn13(prefix: String): Gen[String] =
    digits(9).map(rest => s"$prefix$rest").map(first12 => first12 + isbn13CheckDigit(first12))

  private val genIsbn13With978: Gen[String] = genIsbn13("978")
  private val genIsbn13With979: Gen[String] = genIsbn13("979")
  private val genIsbn13: Gen[String]        = Gen.oneOf(genIsbn13With978, genIsbn13With979)

  private val genIsbn10: Gen[String] = digits(9).map(first9 => first9 + isbn10CheckDigit(first9))

  private def genDifferentChar(c: Char): Gen[Char] = Gen.numChar.suchThat(_ != c)

  private def mutate(s: String, i: Int, c: Char): String = s.updated(i, c)

  // --- acceptance ---

  property("accepts every well-formed isbn-13") {
    forAllNoShrink(genIsbn13)(s => Isbn(s).map(_.toIsbn13).contains(s))
  }

  property("accepts every well-formed isbn-10 and normalizes it to isbn-13") {
    forAllNoShrink(genIsbn10) { s =>
      val first12 = "978" + s.init
      Isbn(s).map(_.toIsbn13).contains(first12 + isbn13CheckDigit(first12))
    }
  }

  property("accepts every well-formed sbn as an isbn-10 with a leading zero") {
    forAllNoShrink(digits(8)) { rest =>
      val first9 = "0" + rest
      val isbn10 = first9 + isbn10CheckDigit(first9)
      Isbn(isbn10.tail).isDefined && Isbn(isbn10.tail) == Isbn(isbn10)
    }
  }

  // --- normalization ---

  property("ignores hyphens and spaces in the input") {
    forAllNoShrink(genIsbn13, Gen.choose(1, 12), Gen.oneOf('-', ' ')) { (s, at, sep) =>
      val (l, r) = s.splitAt(at)
      Isbn(s"$l$sep$r") == Isbn(s)
    }
  }

  property("is idempotent: parsing the isbn-13 of a parsed isbn yields the same isbn") {
    forAllNoShrink(Gen.oneOf(genIsbn13, genIsbn10)) { s =>
      val parsed = Isbn(s)
      parsed.flatMap(i => Isbn(i.toIsbn13)) == parsed
    }
  }

  // --- conversion ---

  property("round-trips 978 isbn-13 -> isbn-10 -> isbn-13") {
    forAllNoShrink(genIsbn13With978) { s =>
      val i = Isbn(s).get
      i.toIsbn10.flatMap(Isbn(_)) == Some(i)
    }
  }

  property("round-trips isbn-10 -> isbn-13 -> isbn-10") {
    forAllNoShrink(genIsbn10) { s =>
      Isbn(s).flatMap(_.toIsbn10).contains(s)
    }
  }

  property("produces a valid isbn-10 for 978 isbns") {
    forAllNoShrink(genIsbn13With978) { s =>
      val isbn10 = Isbn(s).get.toIsbn10.get
      isbn10.length == 10 && isbn10.last == isbn10CheckDigit(isbn10.take(9))
    }
  }

  property("has no isbn-10 for 979 isbns") {
    forAllNoShrink(genIsbn13With979)(s => Isbn(s).get.toIsbn10.isEmpty)
  }

  property("formats amazon-style as the isbn-13 with a hyphen after the prefix") {
    forAllNoShrink(genIsbn13) { s =>
      Isbn(s).get.toAmazonStyleHyphenatedIsbn13 == s"${s.take(3)}-${s.drop(3)}"
    }
  }

  // --- error detection ---

  property("rejects an isbn-13 with a single altered digit") {
    forAllNoShrink(genIsbn13, Gen.choose(0, 12)) { (s, i) =>
      forAllNoShrink(genDifferentChar(s(i)))(c => Isbn(mutate(s, i, c)).isEmpty)
    }
  }

  property("rejects an isbn-10 with a single altered digit") {
    forAllNoShrink(genIsbn10, Gen.choose(0, 9)) { (s, i) =>
      forAllNoShrink(genDifferentChar(s(i)))(c => Isbn(mutate(s, i, c)).isEmpty)
    }
  }

  property("rejects an isbn-10 with two adjacent different characters transposed") {
    forAllNoShrink(genIsbn10, Gen.choose(0, 8)) { (s, i) =>
      (s(i) != s(i + 1)) ==> {
        val swapped = mutate(mutate(s, i, s(i + 1)), i + 1, s(i))
        Isbn(swapped).isEmpty
      }
    }
  }

  property("rejects strings of the wrong length") {
    forAllNoShrink(Gen.choose(0, 20).suchThat(n => n != 9 && n != 10 && n != 13).flatMap(digits))(s => Isbn(s).isEmpty)
  }

  property("rejects non-digit characters") {
    forAllNoShrink(genIsbn13, Gen.choose(0, 12), Gen.alphaChar) { (s, i, c) =>
      Isbn(mutate(s, i, c)).isEmpty
    }
  }

  property("rejects an isbn-10 whose check digit is replaced by X") {
    forAllNoShrink(genIsbn10.suchThat(!_.endsWith("X")))(s => Isbn(mutate(s, 9, 'X')).isEmpty)
  }

  property("rejects an X in any non-check position of an isbn-10") {
    forAllNoShrink(genIsbn10, Gen.choose(0, 8))((s, i) => Isbn(mutate(s, i, 'X')).isEmpty)
  }

  // --- hyphenation ---

  // Hyphenation is data driven (RangeMessage.xml) and not total: for some valid isbns it falls back
  // to the bare isbn-13 or throws (see the known-bug tests below). These properties therefore only
  // cover isbns that hyphenate successfully.
  private def hyphenated(i: Isbn): Option[String] =
    try Some(i.toHyphenatedIsbn13).filter(_.contains('-'))
    catch { case _: StringIndexOutOfBoundsException => None } // known bug 3, see below

  property("hyphenated isbn-13 only adds hyphens to the isbn-13") {
    forAllNoShrink(genIsbn13) { s =>
      val i = Isbn(s).get
      hyphenated(i).isDefined ==> (hyphenated(i).get.filterNot(_ == '-') == s)
    }
  }

  property("hyphenated isbn-10 only adds hyphens to the isbn-10") {
    forAllNoShrink(genIsbn13With978) { s =>
      val i = Isbn(s).get
      hyphenated(i).isDefined ==> (i.toHyphenatedIsbn10.map(_.filterNot(_ == '-')) == i.toIsbn10)
    }
  }

  property("hyphenated isbn-13 has five non-empty elements matching the accessors") {
    forAllNoShrink(genIsbn13) { s =>
      val i = Isbn(s).get
      hyphenated(i).isDefined ==> {
        val parts = hyphenated(i).get.split('-').toSeq
        parts.length == 5 && parts.forall(_.nonEmpty) &&
        parts ==
          Seq(i.prefixElement, i.registrationGroupElement, i.registrantElement, i.publicationElement, i.checkDigit)
      }
    }
  }

  // --- known bugs ---
  // These pin the CURRENT, incorrect behavior so that a fix is noticed: when a bug is fixed the
  // test fails, and should be rewritten to assert the correct behavior. Inputs are chosen for
  // stability against the bot-updated RangeMessage.xml where possible.

  // 979-0 is reserved for ISMN (EAN.UCC rule length 0), so it never hyphenates.
  test("known bug: an isbn that does not hyphenate throws MatchError from the element accessors") {
    val i = Isbn("9790123456785").get
    assertEquals(i.toHyphenatedIsbn13, "9790123456785")
    intercept[MatchError](i.checkDigit)
  }

  test("known bug: toHyphenatedIsbn10 of an isbn that does not hyphenate drops a digit") {
    // No 978 range is permanently unallocated, so search for a currently unhyphenated 978 isbn.
    val bare   = (0 until 1000).iterator
      .map(n => f"978659$n%03d".take(9) + "000")
      .map(first12 => first12 + isbn13CheckDigit(first12))
      .flatMap(Isbn(_))
      .find(i => i.toHyphenatedIsbn13 == i.value)
      .getOrElse(fail("no unhyphenated 978 isbn found; re-point this test at the current data"))
    val isbn10 = bare.toIsbn10.get
    val result = bare.toHyphenatedIsbn10.get
    assertEquals(result.length, 9) // should be a 10 character isbn-10 once hyphens are removed
    assertNotEquals(result, isbn10)
  }

  test("known bug: hyphenation throws for isbns in 4- and 5-digit registration groups") {
    // Range bounds in RangeMessage.xml are 7 digits wide, so the substring runs past the end.
    intercept[StringIndexOutOfBoundsException](Isbn("9789994909889").get.toHyphenatedIsbn13)
    intercept[StringIndexOutOfBoundsException](Isbn("9789953000008").get.toHyphenatedIsbn13)
  }

  test("known bug: non-ASCII unicode digits are accepted") {
    // Char.isDigit / asDigit accept any Unicode Nd character; these are Arabic-Indic digits.
    val arabicIndic = "\u0669\u0667\u0668\u0660\u0669\u0669\u0669\u0660\u0666\u0663\u0665\u0660" + "7"
    assert(Isbn(arabicIndic).isDefined) // should be None
  }
}
