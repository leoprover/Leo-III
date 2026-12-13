package leo.datastructures.impl

import leo.datastructures.{Term, Literal, Signature}
import leo.modules.HOLSignature.{LitFalse, LitTrue}

protected[impl] sealed abstract class LiteralImpl extends Literal {
  @inline final private def printPol(pol: Boolean): String = if (pol) "t" else "f"
  final def pretty: String = s"[${left.pretty} ≈ ${right.pretty}]^${printPol(polarity)}"
  final def pretty(sig: Signature): String = s"[${left.pretty(sig)} ≈ ${right.pretty(sig)}]^${printPol(polarity)}"
}

object LiteralImpl {
  /** Creates a new (equational) literal with equation `left = right`
    * and polarity `polarity` which is unordered.
    * Note that the resulting literal is only
    * equational if `left/right != $true/$false`. */
  final def mkLit(left: Term, right: Term, pol: Boolean, oriented: Boolean = false): Literal = {
    if (left == LitFalse()) {
      NonEqLiteral(right, !pol)
    } else if (right == LitFalse()) {
      NonEqLiteral(left, !pol)
    } else if (left == LitTrue()) {
      NonEqLiteral(right, pol)
    } else if (right == LitTrue()) {
      NonEqLiteral(left, pol)
    } else EqLiteral(left,right,pol,oriented)
  }

  /** Creates a new (equational) literal of the two terms t1 and t2
    * and polarity `polarity`. During construction, the method
    * tries to order the two terms into and ordered equation left=right,
    * where left >= right wrt. term ordering. If this fails,
    * t1 will be used as left and t2 as right.
    * Note that the resulting literal is only
    * equational if both terms t1 and t2 and not equivalent to $true/$false. */
  final def mkOrdered(t1: Term, t2: Term, pol: Boolean)(implicit sig: Signature): Literal = {
       if (t1 == LitFalse()) {
      NonEqLiteral(t2, !pol)
    } else if (t2 == LitFalse()) {
      NonEqLiteral(t1, !pol)
    } else if (t1 == LitTrue()) {
      NonEqLiteral(t2, pol)
    } else if (t2 == LitTrue()) {
      NonEqLiteral(t1, pol)
    } else {
      import leo.Configuration.{TERM_ORDERING => ord}
      import leo.datastructures.{CMP_EQ, CMP_GT, CMP_LT}
      val cmpResult = ord.compare(t1,t2)(using sig)
      if (cmpResult == CMP_EQ || cmpResult == CMP_GT)
        EqLiteral(t1,t2,pol,true)
      else if (cmpResult == CMP_LT)
        EqLiteral(t2,t1,pol,true)
      else  /* else not comparable */
        EqLiteral(t1,t2,pol,false)
    }
  }

  /** Create new (non-equational) literal with equation
    * `left = $true` and polarity `pol`. */
  @inline final def mkLit(t: Term, pol: Boolean): Literal = {
    NonEqLiteral(t, pol)
  }


  private final case class EqLiteral(left: Term,
                                     right: Term,
                                     polarity: Boolean,
                                     oriented: Boolean) extends LiteralImpl {
    /** Returns true iff the literal is equational, i.e. iff `l` is an equation `s = t` and not
      * `s = $true` or `s = $false`. */
    @inline val equational: Boolean = true
    /** Returns true iff the literal is propositional. */
    @inline val propositional: Boolean = false

    /** Returns true iff the literal is a positive equation. */
    @inline def equation: Boolean = polarity
    /** Returns true iff the literal is an unification constraint. */
    @inline def uni: Boolean = !polarity
    /** Returns true iff the literal is a flex-flex unification constraint, */
    @inline def flexflex: Boolean = uni && {
      // Genuine leading abstractions require ordinary functional extensionality first.
      def flexibleApplication(term: Term): Boolean = term.etaContract match {
        case Term.TermApp(Term.Bound(_, _), _) => true
        case _ => false
      }
      flexibleApplication(left) && flexibleApplication(right)
    }
    /** Returns true iff the literal has a flexible head. */
    @inline val flexHead: Boolean = false

  }

  private final case class NonEqLiteral(left: Term,
                                   polarity: Boolean) extends LiteralImpl {
    /** The left side of the literal's equation.
      * Invariant: `!equational => right = $true or right = $false`.
      * Invariant: `left > right or !oriented` where `>` is a term ordering. */
    @inline val right: Term = LitTrue()
    /** Whether the equation could have been oriented wrt. a term ordering `>`. */
    @inline val oriented: Boolean = true
    /** Returns true iff the literal is equational, i.e. iff `l` is an equation `s = t` and not
      * `s = $true` or `s = $false`. */
    @inline val equational: Boolean = false
    /** Returns true iff the literal is propositional. */
    @inline def propositional: Boolean = left.isAtom

    /** Returns true iff the literal is a positive equation. */
    @inline val equation: Boolean = false
    /** Returns true iff the literal is an unification constraint. */
    @inline val uni: Boolean = false
    /** Returns true iff the literal is a flex-flex unification constraint, */
    @inline val flexflex: Boolean = false
    /** Returns true iff the literal has a flexible head. */
    @inline def flexHead: Boolean = (left.isApp || left.isAtom) && left.flexHead
  }
}
