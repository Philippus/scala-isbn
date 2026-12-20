package nl.gn0s1s.isbn

import scala.annotation.nowarn

@nowarn
final case class Isbn private (value: String) {
  // When the ranges do not allow hyphenating this ISBN, only the prefix and the check digit are known.
  private lazy val elements: Array[String] = {
    val hyphenated = toHyphenatedIsbn13.split('-')

    if (hyphenated.length == 5) hyphenated else Array(value.take(3), "", "", "", value.last.toString)
  }

  lazy val prefixElement: String            = elements(0)
  lazy val registrationGroupElement: String = elements(1)
  lazy val registrantElement: String        = elements(2)
  lazy val publicationElement: String       = elements(3)
  lazy val checkDigit: String               = elements(4)

  def toIsbn10: Option[String] =
    if (value.startsWith("978"))
      Some(Isbn.isbn13toIsbn10(value))
    else
      None

  def toIsbn13: String = value

  def toAmazonStyleHyphenatedIsbn13: String = s"${value.take(3)}-${value.drop(3)}"

  def toHyphenatedIsbn10: Option[String] =
    if (value.startsWith("978")) {
      val isbn10       = Isbn.isbn13toIsbn10(value)
      val hyphenated13 = toHyphenatedIsbn13

      // an isbn-13 that could not be hyphenated is returned as is, and so is the isbn-10
      if (hyphenated13.contains('-')) Some(hyphenated13.drop(4).init ++ isbn10.last.toString) else Some(isbn10)
    } else
      None

  def toHyphenatedIsbn13: String = {
    for {
      ucc              <- Isbn.rangeMessage \ "EAN.UCCPrefixes" \ "EAN.UCC"
      uccPrefix        <- ucc \ "Prefix" if value.startsWith(uccPrefix.text)
      uccRule          <- ucc \ "Rules" \ "Rule"
      uccRange         <- uccRule \ "Range"
      Array(start, end) = uccRange.text.split('-') if start.toInt to end.toInt contains
        Isbn.rangeKey(value, uccPrefix.text.length, start.length)
      uccLength        <- uccRule \ "Length" if uccLength.text.toInt > 0
      group            <- Isbn.rangeMessage \ "RegistrationGroups" \ "Group"
      prefix           <-
        group \ "Prefix" filter
          (node =>
            node.text ==
              s"${uccPrefix.text}-${value.substring(uccPrefix.text.length, uccPrefix.text.length + uccLength.text.toInt)}"
          )
      rule             <- group \ "Rules" \ "Rule"
      range            <- rule \ "Range"
      Array(start, end) = range.text.split('-') if start.toInt to end.toInt contains
        Isbn.rangeKey(value, prefix.text.filterNot(_ == '-').length, start.length)
      length           <- rule \ "Length" if length.text.toInt > 0
    } yield s"${prefix.text}-${value.substring(prefix.text.filterNot(_ == '-').length, prefix.text.filterNot(_ == '-').length + length.text.toInt)}-${value
        .substring(prefix.text.filterNot(_ == '-').length + length.text.toInt, value.length - 1)}-${value.last}"
  }.headOption.getOrElse(value)
}

object Isbn {
  private val file              = scala.io.Source.fromResource("RangeMessage.xml").reader()
  private lazy val rangeMessage = scala.xml.XML.load(file)

  def apply(value: String): Option[Isbn] = {
    val candidate = value.filterNot(ch => ch == '-' || ch == ' ')
    if (isValidIsbn13(candidate))      // isbn-13
      Some(new Isbn(candidate))
    else if (isValidIsbn10(candidate)) // isbn-10
      Some(new Isbn(isbn10toIsbn13(candidate)))
    else if (isValidIsbn10(s"0$candidate")) // sbn
      Some(new Isbn(isbn10toIsbn13(s"0$candidate")))
    else
      None
  }

  // The digits following a prefix, as compared to the bounds of a range. The check digit is not part of
  // it, and a short remainder (e.g. after a 5 digit registration group) is padded with zeros.
  private def rangeKey(value: String, from: Int, width: Int): Int =
    value.init.slice(from, from + width).padTo(width, '0').toInt

  private def isAsciiDigit(ch: Char): Boolean = ch >= '0' && ch <= '9'

  private def isbn13toIsbn10(isbn13: String): String = {
    val isbn10Prefix = isbn13.substring(3, 12)

    s"${isbn10Prefix}${calculateCheckDigitForIsbn10(isbn10Prefix)}"
  }

  private def isbn10toIsbn13(isbn10: String): String = {
    val isbn13Prefix = "978" + isbn10.init

    s"${isbn13Prefix}${calculateCheckDigitForIsbn13(isbn13Prefix)}"
  }

  private def isValidIsbn13(isbn13: String): Boolean =
    isbn13.length == 13 && isbn13.forall(isAsciiDigit) && calculateCheckDigitForIsbn13(isbn13) == isbn13.last

  private def isValidIsbn10(isbn10: String): Boolean =
    isbn10.length == 10 && isbn10.init.forall(isAsciiDigit) && calculateCheckDigitForIsbn10(isbn10) == isbn10.last

  private def calculateCheckDigitForIsbn13(isbn13: String): Char = {
    val isbn13Prefix = isbn13.take(12)
    val res          = isbn13Prefix
      .map(_.asDigit)
      .zip(List.fill(6)(Seq(1, 3)).flatten)
      .foldLeft(0)((z, x) => z + (x._1 * x._2))

    10 - res % 10 match {
      case 10    => '0'
      case digit => (digit + 48).toChar
    }
  }

  private def calculateCheckDigitForIsbn10(isbn10: String): Char = {
    val isbn10Prefix = isbn10.take(9)
    val res          = isbn10Prefix
      .map(_.asDigit)
      .zip(10 to 1 by -1)
      .foldLeft(0)((z, x) => z + (x._1 * x._2))

    (11 - res % 11) % 11 match {
      case 10    => 'X'
      case digit => (digit + 48).toChar
    }
  }
}
