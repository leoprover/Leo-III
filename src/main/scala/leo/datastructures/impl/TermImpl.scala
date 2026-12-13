package leo.datastructures.impl

import leo.datastructures.Position.HeadPos
import leo.datastructures.Type._
import leo.datastructures._
import leo.modules.myAssert

import scala.annotation.tailrec
import scala.language.implicitConversions
import scala.ref.WeakReference


///////////////////////////////////////////////
// Shared-implementation based specialization
// of term interface
///////////////////////////////////////////////

/**
 * Abstract implementation class for DAG-based shared terms
 * in spine notation.
 *
 * @author Alexander Steen
 * @since 04.08.2014
 */
protected[datastructures] sealed abstract class TermImpl(protected[TermImpl] var normal: Boolean = false,
                                                         protected[TermImpl] var etanormal: Boolean = false) extends Term {
  // Predicates on terms
  protected[TermImpl] var _sharing: Term#Sharing = false
  final def sharing: Sharing = _sharing

  final def flexHead: Boolean = flexHead0(0)
  protected[impl] def flexHead0(depth: Int): Boolean

  protected[datastructures] def normalize(termSubst: Subst, typeSubst: Subst): TermImpl
  final def betaNormalize: Term = {
    if (normal) this
    else {
      val erg = normalize(Subst.id, Subst.id)
      erg.markBetaNormal()
      if (sharing) {
        val result = TermImpl.insert0(erg)
        result.markBetaNormal()
        result
      } else erg
    }
  }

  final def etaExpand: Term = {
    if (isVariable && ty.isFunType) etaExpand0
    else if (etanormal) this
    else {
      val betanf = this.betaNormalize.asInstanceOf[TermImpl]
      val res = betanf.etaExpand0
      res.markBetaEtaNormal()
      res
    }
  }
  protected[datastructures] def etaExpand0: TermImpl

  final def etaContract: Term = this.betaNormalize.asInstanceOf[TermImpl].etaContract0
  protected[datastructures] def etaContract0: TermImpl

  final def isBetaNormal: Boolean = normal
  final def isEtaNormal: Boolean = etanormal
  protected[impl] def markBetaNormal(): Unit
  protected[impl] def markBetaEtaNormal(): Unit

  final def closure(termSubst: Subst, typeSubst: Subst): Term = TermClos(this, (termSubst, typeSubst))
  final def termClosure(subst: Subst): Term = TermClos(this, (subst, Subst.id))
  final def typeClosure(tySubst: Subst): Term = TermClos(this, (Subst.id, tySubst))
//    this.normalize(subst, Subst.id)

//  override final def hashCode(): Int = super.hashCode()

  // Substitutions

  // Other
  final lazy val symbols: Multiset[Signature.Key] = Multiset.fromMap(symbolMap.view.mapValues(_._1).toMap)
  private final lazy val _vars0: (Multiset[Int], Set[Int]) = vars0(0)
  final def vars: Multiset[Int] = _vars0._1
  final def headVars: Set[Int] = _vars0._2
  protected[impl] def vars0(depth: Int): (Multiset[Int], Set[Int])
  // FV Indexing utility
  type Count = Int
  type Depth = Int
  protected[impl] def symbolMap: Map[Signature.Key, (Count, Depth)]
  @inline final private def fuseSymbolMapFunction(a: (Count, Depth), b: (Count, Depth)) = (a._1 + b._1, Math.max(a._2, b._2))
  final protected[impl] def fuseSymbolMap(map1: Map[Signature.Key, (Count, Depth)], map2: Map[Signature.Key, (Count, Depth)]): Map[Signature.Key, (Count, Depth)] = mergeMapsBy(map1,map2, fuseSymbolMapFunction)(0,0)

  @inline final def fvi_symbolFreqOf(symbol: Signature.Key): Int = symbolMap.getOrElse(symbol, (0,0))._1
  @inline final def fvi_symbolDepthOf(symbol: Signature.Key): Int = symbolMap.getOrElse(symbol, (0,0))._2
}

/////////////////////////////////////////////////
// Implementation of specific term constructors
/////////////////////////////////////////////////

/** Representation of terms that are in (weak) head normal form. */
protected[impl] final case class Root(hd: Head, args: Spine) extends TermImpl {
  /* Terms are immutable and are keys everywhere (the sharing tables, the clause
     sets); the generated hash code walked the whole term at every call, and that
     was 14 per cent of the running time on TPTP library problems.  It is computed
     once now, with the value the case class would compute -- the expression the
     compiler generates, with the class's seed as it stands in the bytecode of 1.7.0 --
     so no table iterates differently; equality asks it before walking.  A lazy val: a
     plain val is read while the object is still being built and is then 0, which
     changed the search. */
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, -920296880, true)
  override final def equals(that: Any): Boolean = that match {
    case o: Root => (this eq o) || (hashCode == o.hashCode && hd == o.hd && args == o.args)
    case _ => false
  }
  import TermImpl.{headToTerm, mkRedex, mkRoot}

  protected[impl] def markBetaNormal(): Unit = {
    this.normal = true
    args.markBetaNormal()
  }
  protected[impl] def markBetaEtaNormal(): Unit = {
    this.normal = true; this.etanormal = true
    args.markBetaEtaNormal()
  }

  // Predicates on terms
  override def isAtom: Boolean = args == SNil
  override def isConstant: Boolean = isAtom && hd.isConstant
  override def isVariable: Boolean = isAtom && hd.isBound
  override def isNumber: Boolean = isAtom && hd.isNumber
  override def isTermAbs: Boolean = false
  override def isTypeAbs: Boolean = false
  override def isApp: Boolean = args != SNil

  override protected[impl] def flexHead0(depth: Int): Boolean = hd match {
    case BoundIndex(_, scope) => scope > depth
    case _ => false
  }

  // Handling def. expansion
  override def δ_expandable(implicit sig: Signature): Boolean = hd.defExpandable(sig) || args.δ_expandable(sig)
  override def δ_expand(rep: Int)(implicit sig: Signature): Term = mkRedex(hd.defExpand(rep)(sig), args.δ_expand(rep)(sig))
  override def δ_expand(implicit sig: Signature): Term = mkRedex(hd.defExpand(sig), args.δ_expand(sig))
  override def δ_expand_upTo(symbs: Set[Signature.Key])(implicit sig: Signature): Term = hd match {
    case Atom(key,_) if !symbs.contains(key) => {
      val meta = sig(key)
      if (meta.hasDefn && !meta._defn.symbols.contains(key) && !isPropSet(Signature.PropSkolemConstant, meta.flag)) {
        mkRedex(meta._defn.δ_expand_upTo(symbs)(using sig), args.δ_expand_upTo(symbs)(sig))
      } else {
        mkRoot(hd, args.δ_expand_upTo(symbs)(sig))
      }
    }
    case _ => mkRoot(hd, args.δ_expand_upTo(symbs)(sig))
  }

  // Queries on terms
  override def ty: Type = ty0(hd.ty, args)
  @tailrec private def ty0(funty: Type, s: Spine): Type = s match {
    case SNil => funty
    case App(s0,tail) => funty match {
      case (_ -> out) => ty0(out, tail)
      case _ => throw NotWellTypedException("A symbol without function type is applied like a function.", this) // this should not happen if well-typed
    }
    case TyApp(s0,tail) => funty match {
      case tt@(PolyType(_)) => ty0(tt.instantiate(s0), tail)
      case _ => throw NotWellTypedException(this) // this should not happen if well-typed
    }
    case _ => throw new IllegalArgumentException("closure occured in term")// other cases do not apply
  }
  override lazy val fv: Set[(Int, Type)] = hd match {
    case BoundIndex(ty,i) => args.fv + ((i, ty))
    case _ => args.fv
  }
  override lazy val tyFV: Set[Int] = args.tyFV union hd.ty.typeVars.map(BoundType.unapply(_).get)
  override lazy val typeSymbols: Set[Signature.Key] = hd match {
    case HeadClosure(_, _) => betaNormalize.typeSymbols
    case _ => args.typeSymbols union hd.ty.symbols
  }
  override def vars0(depth: Int): (Multiset[Int], Set[Int]) = hd match {
    case BoundIndex(_, idx) if idx > depth =>
      val argVars = args.vars0(depth)
      if (args.length == 0) (argVars._1 + (idx-depth), argVars._2)
      else (argVars._1 + (idx-depth), argVars._2 + (idx-depth))
    case _ => args.vars0(depth)
  }

  override lazy val symbolMap: Map[Signature.Key, (Count, Depth)] = {
    hd match {
      case BoundIndex(_,_) => args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap
      case Atom(key,_)             =>  fuseSymbolMap(Map(key -> (1,1)), args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap)
      case HeadClosure(Atom(key,_), _) => fuseSymbolMap(Map(key -> (1,1)), args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap)
      case HeadClosure(BoundIndex(_, scope), subs) => subs._1.substBndIdx(scope) match {
        case BoundFront(_) => args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap
        case TermFront(t) => fuseSymbolMap(t.asInstanceOf[TermImpl].symbolMap, args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap)
        case TypeFront(_) => throw new IllegalArgumentException("Type substitute found in term substition") // This should never happen
      }
      case HeadClosure(HeadClosure(h, s2), s1) => fuseSymbolMap(HeadClosure(h, (s2._1 o s1._1, s2._2 o s1._2)).symbolMap, args.symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap)
      case _ => Map()
    }
  }

  override lazy val headSymbol: Root = Root(hd, SNil)
  override val headSymbolDepth = 0
  override lazy val feasibleOccurrences: Map[Term,Set[Position]] = if (args.length == 0)
    Map(this.asInstanceOf[Term] -> Set(Position.root))
  else
    fuseMaps(Map(this.asInstanceOf[Term] -> Set(Position.root)), args.feasibleOccurences)
  override lazy val size: Int = 2 + args.size

  // Other operations
  override lazy val etaExpand0: TermImpl = {
    if (hd.ty.isFunType) {
      val hdFunParamTypes = hd.ty.funParamTypes
      if (args.length < hdFunParamTypes.length) {
        // Introduce new lambda binders, number = missing #args
        var missing = hdFunParamTypes.length - args.length
        // Lift head if it is a variable (lift by number of new lambdas)
        val newHead = hd match {
          case BoundIndex(t, sc) => BoundIndex(t, sc + missing)
          case _ => hd
        }
        // Lift arguments and eta expand recursively
        val liftedArgs = args.normalize(Subst.shift(missing), Subst.id).etaExpand
        // produce new list of bound variables (decreasing index)
        val newTypes = hdFunParamTypes.drop(args.length)
        val newSpineSuffix: Spine = newTypes.foldLeft(SNil.asInstanceOf[Spine]){case (s, t) => {val r = s ++ App(Root(BoundIndex(t, missing), SNil).etaExpand,SNil); missing = missing - 1; r}}
        val newSpine = liftedArgs ++ newSpineSuffix
        // combine and prefix with lambdas
        val liftedBody: TermImpl = Root(newHead, newSpine)
        newTypes.foldRight(liftedBody){case (ty, t) => TermAbstr(ty, t)}
      } else {
        Root(hd, args.etaExpand)
      }
    }
    else if (hd.ty.isPolyType) {
      // drop all prefix-type arguments, get rest
      val (tyArgs, restArgs) = getFirstNTyArgs(args, hd.ty.polyPrefixArgsCount)
      myAssert(tyArgs.size == hd.ty.polyPrefixArgsCount)
      // Now do the same as above for function types, but with typeBody as functional type
      // and with restArgs as Args to count/expand
      val typeBody = hd.ty.instantiate(tyArgs)
      val hdFunParamTypes = typeBody.funParamTypes
      if (restArgs.length < hdFunParamTypes.length) {
        // Introduce new lambda binders, number = missing #args
        var missing = hdFunParamTypes.length - restArgs.length
        // Lift head if it is a variable (lift by number of new lambdas)
        val newHead = hd match {
          case BoundIndex(t, sc) => BoundIndex(t, sc + missing)
          case _ => hd
        }
        // Lift arguments and eta expand recursively
        val liftedArgs = args.normalize(Subst.shift(missing), Subst.id).etaExpand
        // produce new list of bound variables (decreasing index)
        val newTypes = hdFunParamTypes.drop(restArgs.length)
        val newSpineSuffix: Spine = newTypes.foldLeft(SNil.asInstanceOf[Spine]){case (s, t) => {val r = s ++ App(Root(BoundIndex(t, missing), SNil),SNil); missing = missing - 1; r}}
        val newSpine = liftedArgs ++ newSpineSuffix
        // combine and prefix with lambdas
        val liftedBody: TermImpl = Root(newHead, newSpine)
        newTypes.foldRight(liftedBody){case (ty, t) => TermAbstr(ty, t)}
      } else
        Root(hd, args.etaExpand)
    } else this
  }
  private def getFirstNTyArgs(sp: Spine, n: Int): (Seq[Type], Spine) = getFirstNTyArgs0(sp, n, Seq())
  private def getFirstNTyArgs0(sp: Spine, n: Int, acc: Seq[Type]): (Seq[Type], Spine) = n match {
    case 0 => (acc.reverse, sp)
    case _ => sp match {
      case TyApp(typ, tail) => getFirstNTyArgs0(tail, n-1, typ +: acc)
      case _ => throw new IllegalArgumentException
    }
  }
  override def etaContract0: TermImpl = Root(hd, args.etaContract)

  override def replace(what: Term, by: Term): Term = {
    if (this == what) by
    else {
      if (hd.toTerm == what) Redex(by, args.replace(what, by))
      else Root(hd, args.replace(what, by))
    }
  }
  override def replaceAt(at: Position, by: Term): Term = if (at == Position.root)
                                                  by
                                                else
                                                  at match {
                                                    case HeadPos() => Redex(by, args)
                                                    case _ => Root(hd, args.replaceAt(at, by))
                                                  }

  override def normalize(termSubst: Subst, typeSubst: Subst): TermImpl = {
    val termSubstNF = termSubst //.normalize
    val typeSubstNF = typeSubst //.normalize

    hd match {
      case Atom(_,_) | Integer(_) | RationalNumber(_, _) | RealNumber(_, _, _) => Root(hd, normalizeSpine(args,termSubstNF, typeSubstNF))
      case b@BoundIndex(t, scope) => b.substitute(termSubstNF) match {
        case BoundFront(j) => Root(BoundIndex(t.substitute(typeSubstNF), j), normalizeSpine(args,termSubstNF, typeSubstNF))
        case TermFront(t) => Redex(t, args).normalize0(Subst.id,Subst.id, termSubstNF, typeSubstNF)
        case _ => throw new IllegalArgumentException("type front found where it was not expected")
      }
      case HeadClosure(h2, (termSubst2, typeSubst2)) => h2 match {
        case Atom(_,_) | Integer(_) | RationalNumber(_, _) | RealNumber(_, _, _)  => Root(h2, normalizeSpine(args,termSubst, typeSubst))
        case b@BoundIndex(t, scope) => b.substitute(termSubst2.comp(termSubst)) match {
          case BoundFront(j) => Root(BoundIndex(t.substitute(typeSubst2 o typeSubst), j), args.normalize(termSubst, typeSubst))
          case TermFront(t) => Redex(t, args).normalize0(Subst.id, Subst.id, termSubst, typeSubst)
          case _ => throw new IllegalArgumentException("type front found where it was not expected")
        }
        case HeadClosure(h3, (termSubst3, typeSubst3)) => Root(HeadClosure(h3, (termSubst3 o termSubst2, typeSubst3 o typeSubst2)), args).asInstanceOf[TermImpl].normalize(termSubst, typeSubst)
      }
    }
  }

  private def normalizeSpine(sp: Spine, termSubst: Subst, typeSubst: Subst): Spine = sp.normalize(termSubst, typeSubst)

  /** Pretty */
  override def pretty: String = s"${hd.pretty} ⋅ (${args.pretty})"
  override def pretty(sig: Signature): String = if (args == SNil)
    s"${hd.pretty(sig)}"
  else
    s"${hd.pretty(sig)} ⋅ (${args.pretty(sig)})"
}

// For all terms that have not been normalized, assume they are a redex, represented
// by this term instance
protected[impl] case class Redex(body: Term, args: Spine) extends TermImpl {
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, -357099666, true)
  override final def equals(that: Any): Boolean = that match {
    case o: Redex => (this eq o) || (hashCode == o.hashCode && body == o.body && args == o.args)
    case _ => false
  }
  import TermImpl.mkRedex

  final protected[impl] def markBetaNormal(): Unit = {
    throw new IllegalArgumentException("Cannot mark Redex as Beta-Normal")
  }
  final protected[impl] def markBetaEtaNormal(): Unit = {
    throw new IllegalArgumentException("Cannot mark Redex as Beta-Normal")
  }

  // Predicates on terms
  @inline final val isAtom = false
  @inline final val isConstant = false
  @inline final val isVariable = false
  @inline final def isNumber: Boolean = false
  @inline final val isTermAbs = false
  @inline final val isTypeAbs = false
  @inline final val isApp = true
  protected[impl] def flexHead0(depth: Int): Boolean = body.asInstanceOf[TermImpl].flexHead0(depth)

  // Handling def. expansion
  final def δ_expandable(implicit sig: Signature): Boolean = body.δ_expandable(using sig) || args.δ_expandable(sig)
  final def δ_expand(rep: Int)(implicit sig: Signature): Redex = mkRedex(body.δ_expand(rep)(using sig), args.δ_expand(rep)(sig))
  final def δ_expand(implicit sig: Signature): Redex = mkRedex(body.δ_expand(using sig), args.δ_expand(sig))
  final def δ_expand_upTo(symbs: Set[Signature.Key])(implicit sig: Signature): Term = mkRedex(body.δ_expand_upTo(symbs)(using sig), args.δ_expand_upTo(symbs)(sig))

  // Queries on terms
  lazy val ty: Type = ty0(body.ty, args)
  private def ty0(funty: Type, s: Spine): Type = s match {
    case SNil => funty
    case App(s0,tail) => funty match {
      case (_ -> out) => ty0(out, tail)
      case _ => throw NotWellTypedException(this) // this should not happen if well-typed
    }
    case TyApp(s0,tail) => funty match {
      case tt@(PolyType(_)) => ty0(tt.instantiate(s0), tail)
      case _ => throw NotWellTypedException(this) // this should not happen if well-typed
    }
    case _ => throw new IllegalArgumentException("closure occured in term")// other cases do not apply
  }
  lazy val fv: Set[(Int, Type)] = body.fv union args.fv
  lazy val tyFV: Set[Int] = body.tyFV union args.tyFV
  lazy val typeSymbols: Set[Signature.Key] = body.typeSymbols union args.typeSymbols
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = {
    val bodyVars0 = body.asInstanceOf[TermImpl].vars0(depth)
    val argsVars0 = args.vars0(depth)
    if (args.length == 0) (bodyVars0._1 `sum` argsVars0._1, argsVars0._2)
    else  (bodyVars0._1 `sum` argsVars0._1, bodyVars0._2 union argsVars0._2)
  }

  lazy val symbolMap: Map[Signature.Key, (Count, Depth)] = fuseSymbolMap(body.asInstanceOf[TermImpl].symbolMap, args.symbolMap.view.mapValues{case (c,d) => (c,d+1)}.toMap)
  lazy val headSymbol = body.headSymbol
  lazy val headSymbolDepth: Int = 1 + body.headSymbolDepth
  lazy val size: Int = 1 + body.size + args.size
  lazy val feasibleOccurrences: Map[Term,Set[Position]] = fuseMaps(fuseMaps(Map(this.asInstanceOf[Term] -> Set(Position.root)), body.feasibleOccurrences.view.mapValues(_.map(_.prependHeadPos)).toMap), args.feasibleOccurences)
  // Other operations
  def etaExpand0: TermImpl = throw new IllegalArgumentException("this should not have happend. calling eta expand on not beta normalized term")
  def etaContract0: TermImpl = throw new IllegalArgumentException("this should not have happend. calling eta expand on not beta normalized term")

  final def replace(what: Term, by: Term): Term = if (this == what)
                                              by
                                            else
                                              Redex(body.replace(what, by), args.replace(what, by))
  final def replaceAt(at: Position, by: Term): Term = if (at == Position.root)
                                                  by
                                                else
                                                  at match {
                                                    case HeadPos() => Redex(by, args)
                                                    case _ => Redex(body, args.replaceAt(at, by))
                                                  }

  final def normalize(termSubst: Subst, typeSubst: Subst): TermImpl = normalize0(termSubst, typeSubst, termSubst, typeSubst)

  @tailrec
  protected[impl] final def normalize0(headTermSubst: Subst, headTypeSubst: Subst, spineTermSubst: Subst, spineTypeSubst: Subst): TermImpl = args match {
    case SNil => body.asInstanceOf[TermImpl].normalize(headTermSubst, headTypeSubst)
    case SpineClos(sp2, (spTermSubst, spTypeSubst)) => Redex(body, sp2).normalize0(headTermSubst, headTypeSubst, spTermSubst o spineTermSubst, spTypeSubst o spineTypeSubst)
    case other => body match {
      case TermAbstr(t,b) => other match {
        case App(s0, tail) => Redex(b, tail).normalize0(TermFront(TermClos(s0, (spineTermSubst, spineTypeSubst))) +: headTermSubst, headTypeSubst, spineTermSubst, spineTypeSubst)
        case _ => throw new IllegalArgumentException("malformed expression")
      }
      case TypeAbstr(b)   => other match {
        case TyApp(t, tail) => Redex(b, tail).normalize0(headTermSubst, TypeFront(t.substitute(spineTypeSubst)) +: headTypeSubst, spineTermSubst, spineTypeSubst)
        case _ => throw new IllegalArgumentException("malformed expression")
      }
      case Root(h,s) => Root(HeadClosure(h, (headTermSubst, headTypeSubst)), s.merge((headTermSubst, headTypeSubst),args,(spineTermSubst, spineTypeSubst))).normalize(Subst.id, Subst.id)
      case Redex(b,args2) => Redex(b, args2.merge((headTermSubst, headTypeSubst),args,(spineTermSubst, spineTypeSubst))).normalize0(headTermSubst, headTypeSubst, Subst.id, Subst.id)
      case TermClos(t, (termSubst2, typeSubst2)) => Redex(t, args).normalize0(termSubst2 o headTermSubst, typeSubst2 o headTypeSubst, spineTermSubst, spineTypeSubst)
    }
  }

  /** Pretty */
  final def pretty: String = s"[${body.pretty}] ⋅ (${args.pretty})"
  final def pretty(sig: Signature): String =  s"[${body.pretty(sig)}] ⋅ (${args.pretty(sig)})"
}

protected[impl] case class TermAbstr(typ: Type, body: Term) extends TermImpl {
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, -777815312, true)
  override final def equals(that: Any): Boolean = that match {
    case o: TermAbstr => (this eq o) || (hashCode == o.hashCode && typ == o.typ && body == o.body)
    case _ => false
  }
  import TermImpl.mkTermAbstr

  final protected[impl] def markBetaNormal(): Unit = {
    this.normal = true
    body.asInstanceOf[TermImpl].markBetaNormal()
  }
  final protected[impl] def markBetaEtaNormal(): Unit = {
    this.normal = true; this.etanormal = true
    body.asInstanceOf[TermImpl].markBetaEtaNormal()
  }

  // Predicates on terms
  @inline final val isAtom = false
  @inline final val isConstant = false
  @inline final val isVariable = false
  @inline final def isNumber: Boolean = false
  @inline final val isTermAbs = true
  @inline final val isTypeAbs = false
  @inline final val isApp = false
  protected[impl] def flexHead0(depth: Int): Boolean = body.asInstanceOf[TermImpl].flexHead0(depth+1)

  // Handling def. expansion
  final def δ_expandable(implicit sig: Signature): Boolean = body.δ_expandable(using sig)
  final def δ_expand(rep: Int)(implicit sig: Signature): TermImpl = mkTermAbstr(typ, body.δ_expand(rep)(using sig))
  final def δ_expand(implicit sig: Signature): TermImpl = mkTermAbstr(typ, body.δ_expand(using sig))
  final def δ_expand_upTo(symbs: Set[Signature.Key])(implicit sig: Signature): Term = mkTermAbstr(typ, body.δ_expand_upTo(symbs)(using sig))

  // Queries on terms
  lazy val ty: Type = typ ->: body.ty
  lazy val fv: Set[(Int, Type)] = body.fv.map{case (i,t) => (i-1,t)}.filter(_._1 > 0)
  lazy val tyFV: Set[Int] = typ.typeVars.map(BoundType.unapply(_).get) union body.tyFV
  lazy val typeSymbols: Set[Signature.Key] = typ.symbols union body.typeSymbols
  def vars0(depth: Int): (Multiset[Int],Set[Int]) = body.asInstanceOf[TermImpl].vars0(depth+1)
  lazy val symbolMap: Map[Signature.Key, (Count, Depth)] = body.asInstanceOf[TermImpl].symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap
  lazy val headSymbol = body.headSymbol
  lazy val headSymbolDepth: Int = 1 + body.headSymbolDepth
  lazy val size: Int = 1 + body.size
  lazy val feasibleOccurrences: Map[Term,Set[Position]] = {
    val bodyOccurrences = body.feasibleOccurrences
    var filteredOccurrences: Map[Term, Set[Position]] = Map()
    val bodyOccIt = bodyOccurrences.iterator
    while (bodyOccIt.hasNext) {
      val (subterm, positions) = bodyOccIt.next()
      val newPositions = positions.filterNot(p => subterm.looseBounds.contains(1+p.abstractionCount))
      if (newPositions.nonEmpty) {
        filteredOccurrences = filteredOccurrences + (subterm -> newPositions.map(_.prependAbstrPos))
      }
    }
    fuseMaps(
      Map(this.asInstanceOf[Term] -> Set(Position.root)),
      filteredOccurrences
    )
  }
//  lazy val feasibleOccurrences = fuseMaps(Map(this.asInstanceOf[Term] -> Set(Position.root)),body.feasibleOccurrences.filterNot { oc => oc._1.looseBounds.contains(1)}.mapValues(_.map(_.prependAbstrPos)))

  // Other operations
  lazy val etaExpand0: TermImpl = TermAbstr(typ, body.asInstanceOf[TermImpl].etaExpand0)

  final def etaContract0: TermImpl = {
    import Term.{∙, TypeLambda, Bound}
    val (body0, abstractedTypes) = collectLambdas(this)
    body0 match {
      case Root(f, args) =>
        var revArgs = args.asTerms.reverse
        var curEtaArg = 0
        var done = false
        while(revArgs.nonEmpty && !done && curEtaArg < abstractedTypes.size) {
          val arg = revArgs.head
          if (arg.isRight) done = true
          else {
            val termArg = arg.left.get
            val maybeBound = Bound.unapply(termArg)
            if (maybeBound.isDefined) {
              val idx = maybeBound.get._2
              if (idx == curEtaArg + 1) {
                val freevarsInRestTerm = TermImpl.headToTerm(f).looseBounds union revArgs.tail.flatMap(_.fold(_.looseBounds, _ => Set[Int]())).toSet
                if (!freevarsInRestTerm.contains(idx)) {
                  curEtaArg += 1
                  revArgs = revArgs.tail
                } else done = true
              } else done = true
            } else done = true
          }
        }
        if (curEtaArg > 0) {
          val contractedArgs = args.dropRight(curEtaArg).etaContract
          val result = Root(f, contractedArgs)
          val lowered = result.substitute(Subst.shift(-curEtaArg)) // TODO: Check
          abstractedTypes.dropRight(curEtaArg).foldRight(lowered.asInstanceOf[TermImpl]){case (ty, term) => TermAbstr(ty, term)}
        } else abstractedTypes.foldRight(body0.asInstanceOf[TermImpl].etaContract0){case (ty, term) => TermAbstr(ty, term)}
      case _ => assert(false); throw new IllegalArgumentException
    }
  }

  final def replace(what: Term, by: Term): Term = if (this == what)
                                              by
                                            else
                                              TermAbstr(typ, body.replace(what, by))
  final def replaceAt(at: Position, by: Term): Term = if (at == Position.root)
                                                  by
                                                else
                                                  TermAbstr(typ, body.replaceAt(at.tail, by))

  final def normalize(termSubst: Subst, typeSubst: Subst): TermAbstr =
    TermAbstr(typ.substitute(typeSubst), body.asInstanceOf[TermImpl].normalize(termSubst.sink, typeSubst))

  /** Pretty */
  final def pretty: String = s"λ[${typ.pretty}]. (${body.pretty})"
  final def pretty(sig: Signature): String =  s"λ[${typ.pretty(sig)}]. (${body.pretty(sig)})"
}

protected[impl] case class TypeAbstr(body: Term) extends TermImpl {
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, 1191903704, true)
  override final def equals(that: Any): Boolean = that match {
    case o: TypeAbstr => (this eq o) || (hashCode == o.hashCode && body == o.body)
    case _ => false
  }
  import TermImpl.mkTypeAbstr
  import Type.PolyType

  final protected[impl] def markBetaNormal(): Unit = {
    this.normal = true
    body.asInstanceOf[TermImpl].markBetaNormal()
  }
  final protected[impl] def markBetaEtaNormal(): Unit = {
    this.normal = true; this.etanormal = true
    body.asInstanceOf[TermImpl].markBetaEtaNormal()
  }

  // Predicates on terms
  @inline final val isAtom = false
  @inline final val isConstant = false
  @inline final val isVariable = false
  @inline final def isNumber: Boolean = false
  @inline final val isTermAbs = false
  @inline final val isTypeAbs = true
  @inline final val isApp = false
  protected[impl] def flexHead0(depth: Int): Boolean = body.asInstanceOf[TermImpl].flexHead0(depth)

  // Handling def. expansion
  final def δ_expandable(implicit sig: Signature): Boolean = body.δ_expandable(using sig)
  final def δ_expand(rep: Int)(implicit sig: Signature): TermImpl = mkTypeAbstr(body.δ_expand(rep)(using sig))
  final def δ_expand(implicit sig: Signature): TermImpl = mkTypeAbstr(body.δ_expand(using sig))
  final def δ_expand_upTo(symbs: Set[Signature.Key])(implicit sig: Signature): Term = mkTypeAbstr(body.δ_expand_upTo(symbs)(using sig))

  // Queries on terms
  lazy val ty: Type = mkPolyType(body.ty)
  lazy val fv: Set[(Int, Type)] = body.fv
  lazy val tyFV: Set[Int] = body.tyFV.map(_ - 1).filter(_ > 0)
  lazy val typeSymbols: Set[Signature.Key] = body.typeSymbols
  def vars0(depth: Int): (Multiset[Int],Set[Int]) = body.asInstanceOf[TermImpl].vars0(depth)
  lazy val symbolMap: Map[Signature.Key, (Count, Depth)] = body.asInstanceOf[TermImpl].symbolMap.view.mapValues {case (c,d) => (c,d+1)}.toMap
  lazy val headSymbol = body.headSymbol
  lazy val headSymbolDepth: Int = 1 + body.headSymbolDepth

  lazy val size: Int = 1 + body.size
  lazy val feasibleOccurrences = body.feasibleOccurrences // FIXME

  // Other operations
  lazy val etaExpand0: TermImpl = TypeAbstr(body.asInstanceOf[TermImpl].etaExpand0)

  final def etaContract0: TermImpl = TypeAbstr(body.asInstanceOf[TermImpl].etaContract0)

  final def replace(what: Term, by: Term): Term = if (this == what)
                                              by
                                            else
                                              TypeAbstr(body.replace(what, by))
  final def replaceAt(at: Position, by: Term): Term = if (at == Position.root)
                                                  by
                                                else
                                                  TypeAbstr(body.replaceAt(at.tail, by))

  final def normalize(termSubst: Subst, typeSubst: Subst): TypeAbstr =
    TypeAbstr(body.asInstanceOf[TermImpl].normalize(termSubst, typeSubst.sink))

  /** Pretty */
  final def pretty: String = s"Λ. (${body.pretty})"
  final def pretty(sig: Signature): String =   s"Λ. (${body.pretty(sig)})"
}

protected[impl] case class TermClos(term: Term, σ: (Subst, Subst)) extends TermImpl {
  // Closure should never be handed to the outside

  final protected[impl] def markBetaNormal(): Unit = {
    throw new IllegalArgumentException("Cannot mark closure as beta-normal")
  }
  final protected[impl] def markBetaEtaNormal(): Unit = {
    throw new IllegalArgumentException("Cannot mark closure as beta-eta-normal")
  }

  // Predicates on terms
  @inline final val isAtom = false
  @inline final val isConstant = false
  @inline final val isVariable = false
  @inline final def isNumber: Boolean = false
  @inline final val isTermAbs = false
  @inline final val isTypeAbs = false
  @inline final val isApp = false
  protected[impl] def flexHead0(depth: Int): Boolean = betaNF.flexHead0(depth)

  // Handling def. expansion
  def δ_expandable(implicit sig: Signature) = false // TODO
  def δ_expand(rep: Int)(implicit sig: Signature) = ???
  def δ_expand(implicit sig: Signature) = ???
  def δ_expand_upTo(symbs: Set[Signature.Key])(implicit sig: Signature): Term = ???

  /* Every query below used to beta-normalise the closure afresh: applying the
   * substitution, inserting the result into the shared term bank, and throwing
   * it away again.  A closure is a term and a substitution, both immutable, so
   * its normal form is the same every time it is asked for.  It is now asked
   * for once.
   *
   * That this matters is a consequence of fixing Term.symbolMap to descend
   * into the arguments of a term whose head is a bound variable: symbolMap is
   * one of these queries, and the orderings that choose the given clause ask
   * for it constantly. */
  private lazy val betaNF: TermImpl = betaNormalize.asInstanceOf[TermImpl]

  // Queries on terms
  final def ty = term.ty
  final def fv: Set[(Int, Type)] = betaNF.fv
  final def tyFV: Set[Int] = betaNF.tyFV
  final def typeSymbols: Set[Signature.Key] = betaNF.typeSymbols
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = betaNF.vars0(depth)
  final def symbolMap: Map[Signature.Key, (Count, Depth)] = betaNF.symbolMap
  final def headSymbol = betaNF.headSymbol
  final def headSymbolDepth: Int = 1 + term.headSymbolDepth
  final def feasibleOccurrences = betaNF.feasibleOccurrences
  final def size = term.size // this might not be reasonable, but will never occur when used properly

  // Other operations
  final def etaExpand0: TermImpl = betaNF.etaExpand0

  final def etaContract0: TermImpl = betaNF.etaContract0

  final def replace(what: Term, by: Term): Term = betaNormalize.replace(what, by)
  final def replaceAt(at: Position, by: Term): Term = betaNormalize.replaceAt(at, by)

  final def normalize(termSubst: Subst, typeSubst: Subst): TermImpl =
    term.asInstanceOf[TermImpl].normalize(σ._1 o termSubst, σ._2 o typeSubst)

  /** Pretty */
  final def pretty: String = s"${term.pretty}[${σ._1.pretty}/${σ._2.pretty}]"
  final def pretty(sig: Signature): String =   s"${term.pretty(sig)}[${σ._1.pretty}/${σ._2.pretty}]"
}

/////////////////////////////////////////////////
// Implementation of head symbols
/////////////////////////////////////////////////

protected[impl] sealed abstract class Head extends Pretty with Prettier {
  import TermImpl.{mkRoot, mkSpineNil}
  // Predicates
  def isBound: Boolean
  def isConstant: Boolean
  @inline final def isNumber: Boolean = isInteger || isRational || isReal
  def isInteger: Boolean
  def isRational: Boolean
  def isReal: Boolean

  // Queries
  def ty: Type
  /* Every pattern match on an application (TermImpl.appMatcher) turns the head
     back into a term, and mkRoot answered that with a lookup in the shared
     table each time -- with the head's hash code, recomputed for a BoundIndex,
     at every call.  The answer for a given head is always the same shared root,
     so it is kept.  Keeping it also keeps that root alive, which the table holds
     only weakly; it would otherwise be rebuilt equal, not different. */
  final lazy val toTerm: Term = mkRoot(this, mkSpineNil)

  // Handling def. expansion
  def defExpandable(sig: Signature): Boolean
  def defExpand(rep: Int)(sig: Signature): Term
  def defExpand(sig: Signature): Term
}

protected[impl] final case class BoundIndex(ty: Type, scope: Int) extends Head {
  /* The generated equality compares the type first and the index second.  The
     index is an integer and differs far more often; asking it first spares the
     type comparison (18 per cent of the samples on the ontological-argument
     problems).  Same answer, other order; the hash code stays the generated one. */
  override final def equals(that: Any): Boolean = that match {
    case o: BoundIndex => (this eq o) || (scope == o.scope && ty == o.ty)
    case _ => false
  }
  override final lazy val hashCode: Int = scala.runtime.Statics.finalizeHash(scala.runtime.Statics.mix(scala.runtime.Statics.mix(scala.runtime.Statics.mix(-889275714, 676272660), scala.runtime.Statics.anyHash(ty)), scope), 2)
  // Predicates
  @inline override def isBound = true
  @inline override def isConstant = false
  @inline override def isInteger = false
  @inline override def isRational = false
  @inline override def isReal = false

  // Handling def. expansion
  @inline def defExpandable(sig: Signature): Boolean = false
  @inline def defExpand(rep: Int)(sig: Signature): Term = defExpand(sig)
  @inline def defExpand(sig: Signature): Term = TermImpl.headToTerm(this)

  // Pretty printing
  override def pretty: String = s"$scope:${ty.pretty}"
  override def pretty(sig: Signature): String = s"$scope:${ty.pretty(sig)}"

  // Local definitions
  def substitute(s: Subst): Front = s.substBndIdx(scope)
}


protected[impl] final case class Atom(id: Signature.Key, ty: Type) extends Head {
  // Predicates
  @inline override def isBound = false
  @inline override def isConstant = true
  @inline override def isInteger = false
  @inline override def isRational = false
  @inline override def isReal = false

  // Handling def. expansion
  override def defExpandable(sig: Signature): Boolean = sig(id).hasDefn
  override def defExpand(rep: Int)(sig: Signature): Term = if (rep == 0) TermImpl.headToTerm(this)
  else if (rep > 0) {
    val meta = sig(id)
    if (meta.hasDefn) meta._defn.δ_expand(rep-1)(using sig)
    else TermImpl.headToTerm(this)
  } else {
    //rep  < 0
    val meta = sig(id)
    if (meta.hasDefn) meta._defn.δ_expand(rep)(using sig)
    else TermImpl.headToTerm(this)
  }
  override def defExpand(sig: Signature): Term = defExpand(-1)(sig)

  // Pretty printing
  override def pretty: String = s"const($id, ${ty.pretty})"
  override def pretty(sig: Signature): String = sig(id).name
}

protected[impl] final case class Integer(value: BigInt) extends Head {
  import leo.modules.HOLSignature
  // Predicates
  @inline override def isBound = false
  @inline override def isConstant = false
  @inline override def isInteger = true
  @inline override def isRational = false
  @inline override def isReal = false

  // Handling def. expansion
  @inline def defExpandable(sig: Signature): Boolean = false
  @inline def defExpand(rep: Int)(sig: Signature): Term = defExpand(sig)
  @inline def defExpand(sig: Signature): Term = TermImpl.headToTerm(this)

  // Queries
  override def ty: Type = HOLSignature.int

  // Pretty printing
  override def pretty: String = s"int($value)"
  override def pretty(sig: Signature): String = pretty
}

protected[impl] final case class RationalNumber(numerator: BigInt, denominator: BigInt) extends Head {
  import leo.modules.HOLSignature
  // Predicates
  @inline override def isBound = false
  @inline override def isConstant = false
  @inline override def isInteger = false
  @inline override def isRational = true
  @inline override def isReal = false

  // Handling def. expansion
  @inline def defExpandable(sig: Signature): Boolean = false
  @inline def defExpand(rep: Int)(sig: Signature): Term = defExpand(sig)
  @inline def defExpand(sig: Signature): Term = TermImpl.headToTerm(this)

  // Queries
  override def ty: Type = HOLSignature.rat

  // Pretty printing
  override def pretty: String = s"rat($numerator/$denominator)"
  override def pretty(sig: Signature): String = pretty
}

protected[impl] final case class RealNumber(wholePart: BigInt, decimalPlaces: BigInt, exponent: BigInt) extends Head {
  import leo.modules.HOLSignature
  // Predicates
  @inline override def isBound = false
  @inline override def isConstant = false
  @inline override def isInteger = false
  @inline override def isRational = false
  @inline override def isReal = true

  // Handling def. expansion
  @inline def defExpandable(sig: Signature): Boolean = false
  @inline def defExpand(rep: Int)(sig: Signature): Term = defExpand(sig)
  @inline def defExpand(sig: Signature): Term = TermImpl.headToTerm(this)

  // Queries
  override def ty: Type = HOLSignature.real

  // Pretty printing
  override def pretty: String = s"real($wholePart.${decimalPlaces}E$exponent)"
  override def pretty(sig: Signature): String = pretty
}


protected[impl] final case class HeadClosure(hd: Head, subst: (Subst, Subst)) extends Head {
  // Predicates
  @inline override def isBound = false
  @inline override def isConstant = false
  @inline override def isInteger = false
  @inline override def isRational = false
  @inline override def isReal = false

  // Queries
  override def ty: Type = hd.ty

  // Handling def. expansion
  override def defExpandable(sig: Signature): Boolean = false
  override def defExpand(rep: Int)(sig: Signature): Term = throw new IllegalArgumentException
  override def defExpand(sig: Signature): Term = throw new IllegalArgumentException

  // Pretty printing
  override def pretty: String = s"${hd.pretty}[${subst._1.pretty}/${subst._2.pretty}}]"
  override def pretty(sig: Signature): String = s"${hd.pretty(sig)}[${subst._1.pretty}/${subst._2.pretty}}]"
}


/////////////////////////////////////////////////
// Implementation of spines
/////////////////////////////////////////////////

/**
 * // TODO Documentation
 */
protected[impl] sealed abstract class Spine extends Pretty with Prettier {
  import TermImpl.{mkSpineCons => cons}

  def normalize(termSubst: Subst, typeSubst: Subst): Spine
  def etaExpand: Spine
  def etaContract: Spine

  // Handling def. expansion
  def δ_expandable(sig: Signature): Boolean
  def δ_expand(rep: Int)(sig: Signature): Spine
  def δ_expand(sig: Signature): Spine
  def δ_expand_upTo(symbs: Set[Signature.Key])(sig: Signature): Spine

  // Queries
  def length: Int
  def fv: Set[(Int, Type)]
  def tyFV: Set[Int]
  def typeSymbols: Set[Signature.Key]
  def vars0(depth: Int): (Multiset[Int], Set[Int])
  def symbolMap: Map[Signature.Key, (Int, Int)]
  def asTerms: Seq[Either[Term, Type]]
  def size: Int
  lazy val feasibleOccurences: Map[Term, Set[Position]] =  feasibleOccurrences0(1)
  def feasibleOccurrences0(pos: Int): Map[Term, Set[Position]]
  // Misc
  def merge(subst: (Subst, Subst), sp: Spine, spSubst: (Subst, Subst)): Spine

  def ++(sp: Spine): Spine
  def +(t: TermImpl): Spine = ++(cons(Left(t),SNil))
  def +(t: Type): Spine = ++(cons(Right(t),SNil))

  /** Drop n arguments from spine, fails with IllegalArgumentException if n > length */
  def drop(n: Int): Spine
  def dropRight(n: Int): Spine = {
    val l = this.length
    if (n > l) throw new IllegalArgumentException
    else dropRight0(n, l)
  }
  protected[impl] def dropRight0(n: Int, length: Int): Spine

  def last: Either[Term, Type]
  def init: Spine

  def replace(what: Term, by: Term): Spine
  def replaceAt(at: Position, by: Term): Spine = replaceAt0(at.posHead, at.tail, by)

  def substitute(subst: Subst): Spine

  protected[impl] def replaceAt0(pos: Int, tail: Position, by: Term): Spine
  protected[impl] def markBetaNormal(): Unit
  protected[impl] def markBetaEtaNormal(): Unit
}

protected[impl] case object SNil extends Spine {
  final def normalize(termSubst: Subst, typeSubst: Subst) = SNil
  final val etaExpand: Spine = this
  final val etaContract: Spine = this

  final protected[impl] def markBetaNormal(): Unit = {}
  final protected[impl] def markBetaEtaNormal(): Unit = {}

  // Handling def. expansion
  @inline final def δ_expandable(sig: Signature) = false
  @inline final def δ_expand(rep: Int)(sig: Signature) = SNil
  @inline final def δ_expand(sig: Signature) = SNil
  @inline final def δ_expand_upTo(symbs: Set[Signature.Key])(sig: Signature) = SNil

  // Queries
  final val fv: Set[(Int, Type)] = Set.empty
  final val tyFV: Set[Int] = Set.empty
  final val typeSymbols: Set[Signature.Key] = Set.empty
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = (Multiset.empty, Set.empty)
  final val symbolMap: Map[Signature.Key, (Int, Int)] = Map.empty
  final val length = 0
  final val asTerms = Vector.empty
  final val size = 1
  final def feasibleOccurrences0(pos: Int) = Map.empty

  // Misc
  final def merge(subst: (Subst, Subst), sp: Spine, spSubst: (Subst, Subst)): SpineClos = SpineClos(sp, spSubst)
  final def ++(sp: Spine) = sp

  final def drop(n: Int): Spine = n match {
    case 0 => SNil
    case _ => throw new IllegalArgumentException("Trying to drop elements from nil spine.")
  }
  final def dropRight0(n: Int, length: Int): Spine = n match {
    case 0 => SNil
    case _ => throw new IllegalArgumentException("Trying to drop elements from nil spine.")
  }

  final def last: Either[Term,Type] = throw new IllegalArgumentException("Trying to access last element of Nil")
  final def init: Spine = throw new IllegalArgumentException("Trying to access init of Nil")
  final def replace(what: Term, by: Term): Spine = SNil
  final def replaceAt0(pos: Int, tail: Position, by: Term): Spine = SNil

  final def substitute(subst: Subst): Spine = SNil

  // Pretty printing
  final val pretty = "⊥"
  final def pretty(sig: Signature) = "⊥"
}

protected[impl] case class App(hd: Term, tail: Spine) extends Spine {
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, 641717582, true)
  override final def equals(that: Any): Boolean = that match {
    case o: App => (this eq o) || (hashCode == o.hashCode && hd == o.hd && tail == o.tail)
    case _ => false
  }
  import TermImpl.{mkSpineCons => cons}

  protected[impl] def markBetaNormal(): Unit = {
    hd.asInstanceOf[TermImpl].markBetaNormal()
    tail.markBetaNormal()
  }
  protected[impl] def markBetaEtaNormal(): Unit = {
    hd.asInstanceOf[TermImpl].markBetaEtaNormal()
    tail.markBetaEtaNormal()
  }

  def normalize(termSubst: Subst, typeSubst: Subst): Spine = {
//    if (isIndexed) { // TODO: maybe optimize re-normalization if term is indexed?
//      ???
//    } else {
    cons(Left(hd.asInstanceOf[TermImpl].normalize((termSubst), (typeSubst))), tail.normalize(termSubst, typeSubst))
//    }
  }

  lazy val etaExpand: Spine = App(hd.etaExpand,  tail.etaExpand)
  def etaContract: Spine = App(hd.asInstanceOf[TermImpl].etaContract0, tail.etaContract)

  // Handling def. expansion
  @inline final def δ_expandable(sig: Signature): Boolean = hd.δ_expandable(using sig) || tail.δ_expandable(sig)
  @inline final def δ_expand(rep: Int)(sig: Signature): Spine = cons(Left(hd.δ_expand(rep)(using sig)), tail.δ_expand(rep)(sig))
  @inline final def δ_expand(sig: Signature): Spine = cons(Left(hd.δ_expand(using sig)), tail.δ_expand(sig))
  @inline final def δ_expand_upTo(symbs: Set[Signature.Key])(sig: Signature): Spine = cons(Left(hd.δ_expand_upTo(symbs)(using sig)), tail.δ_expand_upTo(symbs)(sig))

  // Queries
  lazy val fv: Set[(Int, Type)] = hd.fv union tail.fv
  lazy val tyFV: Set[Int] = hd.tyFV union tail.tyFV
  lazy val typeSymbols: Set[Signature.Key] = hd.typeSymbols union tail.typeSymbols
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = {
    val headVars = hd.asInstanceOf[TermImpl].vars0(depth)
    val tailVars = tail.vars0(depth)
    (headVars._1 `sum` tailVars._1, headVars._2 union tailVars._2)
  }
  lazy val symbolMap: Map[Signature.Key, (Int, Int)] = hd.asInstanceOf[TermImpl].fuseSymbolMap(hd.asInstanceOf[TermImpl].symbolMap, tail.symbolMap)
  lazy val length: Int = 1 + tail.length
  lazy val asTerms: Seq[Either[Term,Type]] = Left(hd) +: tail.asTerms
  lazy val size: Int = 1+ hd.size + tail.size
  def feasibleOccurrences0(pos: Int): Map[Term,Set[Position]] = fuseMaps(hd.feasibleOccurrences.view.mapValues(_.map(_.preprendArgPos(pos))).toMap, tail.feasibleOccurrences0(pos+1))

  // Misc
  def merge(subst: (Subst, Subst), sp: Spine, spSubst: (Subst, Subst)): App = App(TermClos(hd, subst), tail.merge(subst, sp, spSubst))
  def ++(sp: Spine): Spine = cons(Left(hd), tail ++ sp)

  final def drop(n: Int): Spine = n match {
    case 0 => this
    case _ => tail.drop(n-1)
  }
  final def dropRight0(n: Int, length: Int): Spine = if (length == n) SNil
  else App(hd, tail.dropRight0(n,length-1))
  lazy val last: Either[Term,Type] = tail match {
    case SNil => Left(hd)
    case _ => tail.last
  }
  lazy val init: Spine = tail match {
    case App(_,SNil) => App(hd, SNil)
    case TyApp(_,SNil) => App(hd, SNil)
    case _ => App(hd, tail.init)
  }

  final def replace(what: Term, by: Term): Spine = if (hd == what)
                                              App(by, tail.replace(what,by))
                                             else
                                              App(hd.replace(what,by), tail.replace(what,by))

  final def replaceAt0(pos: Int, posTail: Position, by: Term): Spine = pos match {
    case 1 if posTail == Position.root => App(by, tail)
    case 1 => App(hd.replaceAt(posTail, by), tail)
    case _ => App(hd, tail.replaceAt0(pos-1, posTail, by))
  }

  final def substitute(subst: Subst): Spine = App(hd.substitute(subst), tail.substitute(subst))

  // Pretty printing
  final def pretty: String = s"${hd.pretty};${tail.pretty}"
  final def pretty(sig: Signature): String = s"${hd.pretty(sig)};${tail.pretty(sig)}"
}

protected[impl] case class TyApp(hd: Type, tail: Spine) extends Spine {
  override final lazy val hashCode: Int = scala.util.hashing.MurmurHash3.productHash(this, -244798555, true)
  override final def equals(that: Any): Boolean = that match {
    case o: TyApp => (this eq o) || (hashCode == o.hashCode && hd == o.hd && tail == o.tail)
    case _ => false
  }
  import TermImpl.{mkSpineCons => cons}

  final protected[impl] def markBetaNormal(): Unit = {
    tail.markBetaNormal()
  }
  final protected[impl] def markBetaEtaNormal(): Unit = {
    tail.markBetaEtaNormal()
  }

  def normalize(termSubst: Subst, typeSubst: Subst): Spine = {
    cons(Right(hd.substitute(typeSubst)), tail.normalize(termSubst, typeSubst))
  }
  lazy val etaExpand: Spine = TyApp(hd,  tail.etaExpand)
  def etaContract: Spine = TyApp(hd, tail.etaContract)

  // Handling def. expansion
  @inline final def δ_expandable(sig: Signature): Boolean = tail.δ_expandable(sig)
  @inline final def δ_expand(rep: Int)(sig: Signature): Spine = cons(Right(hd), tail.δ_expand(rep)(sig))
  @inline final def δ_expand(sig: Signature): Spine = cons(Right(hd), tail.δ_expand(sig))
  @inline final def δ_expand_upTo(symbs: Set[Signature.Key])(sig: Signature): Spine = cons(Right(hd), tail.δ_expand_upTo(symbs)(sig))

  // Queries
  lazy val fv: Set[(Int, Type)] = tail.fv
  lazy val tyFV: Set[Int] = tail.tyFV union hd.typeVars.map(BoundType.unapply(_).get)
  lazy val typeSymbols: Set[Signature.Key] = tail.typeSymbols union hd.symbols
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = tail.vars0(depth)
  lazy val symbolMap: Map[Signature.Key, (Int, Int)] = tail.symbolMap
  lazy val length: Int = 1 + tail.length
  lazy val asTerms: Seq[Either[Term,Type]] = Right(hd) +: tail.asTerms
  lazy val size: Int = 1 + tail.size
  final def feasibleOccurrences0(pos: Int): Map[Term,Set[Position]] = tail.feasibleOccurrences0(pos+1)

  // Misc
  def merge(subst: (Subst, Subst), sp: Spine, spSubst: (Subst, Subst)): TyApp = TyApp(hd.substitute(subst._2), tail.merge(subst, sp, spSubst))
  def ++(sp: Spine): Spine = cons(Right(hd), tail ++ sp)

  final def drop(n: Int): Spine = n match {
    case 0 => this
    case _ => tail.drop(n-1)
  }
  final def dropRight0(n: Int, length: Int): Spine = if (length == n) SNil
  else TyApp(hd, tail.dropRight0(n,length-1))
  lazy val last: Either[Term,Type] = tail match {
    case SNil => Right(hd)
    case _ => tail.last
  }

  lazy val init: Spine = tail match {
    case App(_,SNil) => TyApp(hd, SNil)
    case TyApp(_,SNil) => TyApp(hd, SNil)
    case _ => TyApp(hd, tail.init)
  }
  final def replace(what: Term, by: Term): Spine = TyApp(hd, tail.replace(what,by))
  final def replaceAt0(pos: Int, posTail: Position, by: Term): Spine = pos match {
    case 1 => throw new IllegalArgumentException("Trying to replace term inside of type.")
    case _ => TyApp(hd, tail.replaceAt0(pos-1, posTail, by))
  }

  final def substitute(subst: Subst): Spine = TyApp(hd, tail.substitute(subst))

  // Pretty printing
  final def pretty: String = s"${hd.pretty};${tail.pretty}"
  final def pretty(sig: Signature): String = s"${hd.pretty(sig)};${tail.pretty(sig)}"
}


protected[impl] case class SpineClos(sp: Spine, s: (Subst, Subst)) extends Spine {
  import TermImpl.{mkSpineCons => cons}

  protected[impl] def markBetaNormal(): Unit = {
    throw new IllegalArgumentException("Marked Spine closure as beta-normal.")
  }
  protected[impl] def markBetaEtaNormal(): Unit = {
    throw new IllegalArgumentException("Marked Spine closure as beta-eta-normal.")
  }

  def normalize(termSubst: Subst, typeSubst: Subst): Spine = {
    sp.normalize(s._1 o termSubst, s._2 o typeSubst)
  }
  lazy val etaExpand: Spine = ???
  def etaContract: Spine = ???

  // Handling def. expansion
  final def δ_expandable(sig: Signature) = false // TODO
  final def δ_expand(rep: Int)(sig: Signature) = ???
  final def δ_expand(sig: Signature) = ???
  final def δ_expand_upTo(symbs: Set[Signature.Key])(sig: Signature) = ???
  // Queries
  lazy val fv: Set[(Int, Type)] = ???
  lazy val tyFV: Set[Int] = ???
  lazy val typeSymbols: Set[Signature.Key] = normalize(s._1,s._2).typeSymbols
  def vars0(depth: Int): (Multiset[Int], Set[Int]) = ???
  lazy val symbolMap: Map[Signature.Key, (Int, Int)] = normalize(s._1,s._2).symbolMap
  lazy val length = sp.length
  lazy val asTerms = ???
  lazy val size = sp.size // todo: properly implement
  def feasibleOccurrences0(pos: Int) = Map.empty

  // Misc
  def merge(subst: (Subst, Subst), sp: Spine, spSubst: (Subst, Subst)): Spine = sp.merge((s._1 o subst._1,s._2 o subst._2),sp, spSubst)
  def ++(sp: Spine) = ???

  def drop(n: Int) = ???
  final def dropRight0(n: Int, length: Int) = ???
  def last = ???
  def init = ???

  def replace(what: Term, by: Term): Spine = ???
  def replaceAt0(pos: Int, posTail: Position, by: Term): Spine = ???

  def substitute(subst: Subst): Spine = ???

  // Pretty printing
  final def pretty: String = s"(${sp.pretty}[${s._1.pretty}/${s._2.pretty}])"
  final def pretty(sig: Signature): String = s"(${sp.pretty(sig)}[${s._1.pretty}/${s._2.pretty}])"
}


/////////////////////////////////////////////////
// Companion object for constructors, DAG caching etc.
/////////////////////////////////////////////////
object TermImpl extends TermBank {
  /////////////////////////////////////////////
  // Hash tables for DAG representation of perfectly
  // shared terms
  /////////////////////////////////////////////
  import scala.collection.mutable
//  import mutable.{WeakHashMap => WMap, HashMap => MMap}
  import scala.collection.concurrent.{TrieMap => MMap}

  // atomic symbols (heads)
  final protected[TermImpl] val boundAtoms: MMap[Type, MMap[Int, WeakReference[Head]]] = MMap.empty
  final protected[TermImpl] val symbolAtoms: mutable.Map[Signature.Key, WeakReference[Head]] = mutable.Map.empty
  // composite terms
  final protected[TermImpl] val termAbstractions: MMap[Term, MMap[Type, WeakReference[TermImpl]]] = MMap.empty
  final protected[TermImpl] val typeAbstractions: MMap[Term, WeakReference[TermImpl]] = MMap.empty
  final protected[TermImpl] val roots: MMap[Head, MMap[Spine, WeakReference[TermImpl]]] = MMap.empty
  final protected[TermImpl] val redexes: MMap[Term, MMap[Spine, WeakReference[Redex]]] = MMap.empty
  // Spines
  final protected[TermImpl] val spines: MMap[Either[Term, Type], MMap[Spine, WeakReference[Spine]]] = MMap.empty

  /////////////////////////////////////////////
  // Implementation based constructor methods
  /////////////////////////////////////////////
  // primitive symbols (heads)
  final protected[impl] def mkAtom0(id: Signature.Key, ty: Type): Head =
    symbolAtoms.get(id) match {
      case None => mkAtom1(id, ty)
      case Some(atomRef) =>
        val maybeAtom = atomRef.get
        if (maybeAtom.isDefined) maybeAtom.get else mkAtom1(id, ty)
    }
  @inline final private def mkAtom1(id: Signature.Key, ty: Type): Head = {
    val hd = Atom(id, ty)
    symbolAtoms += (id -> WeakReference(hd))
    hd
  }

  final protected[impl] def mkBoundAtom(t: Type, scope: Int): Head =
    boundAtoms.get(t) match {
      case None => mkBoundAtom0(t, scope)
      case Some(inner) =>
        inner.get(scope) match {
          case None => mkBoundAtom1(t, scope)
          case Some(boundRef) =>
            val maybeBound = boundRef.get
            if (maybeBound.isDefined) maybeBound.get else mkBoundAtom1(t, scope)
        }
    }
  @inline final private def mkBoundAtom0(ty: Type, scope: Int): Head = {
    val hd = BoundIndex(ty, scope)
    boundAtoms += (ty -> MMap(scope -> WeakReference(hd)))
    hd
  }
  @inline final private def mkBoundAtom1(ty: Type, scope: Int): Head = {
    myAssert(boundAtoms.contains(ty))
    val inner = boundAtoms(ty)
    val hd = BoundIndex(ty, scope)
    inner += (scope -> WeakReference(hd))
    hd
  }

  // composite terms
  final protected[impl] def mkRoot(hd: Head, args: Spine): TermImpl =
    roots.get(hd) match {
      case None => mkRoot0(hd, args)
      case Some(inner) =>
        inner.get(args) match {
          case None => mkRoot1(hd, args)
          case Some(rootRef) =>
            val maybeRoot = rootRef.get
            if (maybeRoot.isDefined) maybeRoot.get else mkRoot1(hd, args)
        }
    }
  @inline final private def mkRoot0(hd: Head, args: Spine): TermImpl = {
    val root = Root(hd, args)
    roots += (hd -> MMap(args -> WeakReference(root)))
    root._sharing = true
    root
  }
  @inline final private def mkRoot1(hd: Head, args: Spine): TermImpl = {
    val root = Root(hd, args)
    myAssert(roots.contains(hd))
    val inner = roots(hd)
    inner += (args -> WeakReference(root))
    root._sharing = true
    root
  }

  final protected[impl] def mkRedex(left: Term, args: Spine): Redex =
    redexes.get(left) match {
      case None => mkRedex0(left, args)
      case Some(inner) =>
        inner.get(args) match {
          case None => mkRedex1(left, args)
          case Some(redexRef) =>
            val maybeRedex = redexRef.get
            if (maybeRedex.isDefined) maybeRedex.get else mkRedex1(left, args)
        }
    }
  @inline final private def mkRedex0(left: Term, args: Spine): Redex = {
    val redex = Redex(left, args)
    redexes += (left -> MMap(args -> WeakReference(redex)))
    redex._sharing = true
    redex
  }
  @inline final private def mkRedex1(left: Term, args: Spine): Redex = {
    val redex = Redex(left, args)
    myAssert(redexes.contains(left))
    val inner = redexes(left)
    inner += (args -> WeakReference(redex))
    redex._sharing = true
    redex
  }

  final protected[impl] def mkTermAbstr(t: Type, body: Term): TermImpl =
    termAbstractions.get(body) match {
      case None => mkTermAbstr0(t, body)
      case Some(inner) =>
        inner.get(t) match {
          case None => mkTermAbstr1(t, body)
          case Some(abstrRef) =>
            val maybeAbstr = abstrRef.get
            if (maybeAbstr.isDefined) maybeAbstr.get else mkTermAbstr1(t, body)
        }
    }
  @inline final private def mkTermAbstr0(ty: Type, body: Term): TermImpl = {
    val abs = TermAbstr(ty, body)
    termAbstractions += (body -> MMap(ty -> WeakReference(abs)))
    abs._sharing = true
    abs
  }
  @inline final private def mkTermAbstr1(ty: Type, body: Term): TermImpl = {
    val abs = TermAbstr(ty, body)
    myAssert(termAbstractions.contains(body))
    val inner = termAbstractions(body)
    inner += (ty -> WeakReference(abs))
    abs._sharing = true
    abs
  }

  final protected[impl] def mkTypeAbstr(body: Term): TermImpl =
    typeAbstractions.get(body) match {
      case None => mkTypeAbstr0(body)
      case Some(abstrRef) =>
        val maybeAbstr = abstrRef.get
        if (maybeAbstr.isDefined) maybeAbstr.get else mkTypeAbstr0(body)
    }
  @inline private final def mkTypeAbstr0(body: Term): TermImpl = {
    val abs = TypeAbstr(body)
    abs._sharing = true
    typeAbstractions += ((body, WeakReference(abs)))
    abs
  }

  // Spines
  final protected[impl] def mkSpineNil: Spine = SNil
  final protected[impl] def mkSpineCons(term: Either[Term, Type], tail: Spine): Spine =
    spines.get(term) match {
      case None => mkSpineCons0(term, tail)
      case Some(inner) =>
        inner.get(tail) match {
          case None => mkSpineCons1(term, tail)
          case Some(spineRef) =>
            val maybeSpine = spineRef.get
            if (maybeSpine.isDefined) maybeSpine.get else mkSpineCons1(term, tail)
        }
    }
  @inline final private def mkSpineCons0(term: Either[Term, Type], tail: Spine): Spine = {
    val sp = if (term.isLeft) App(term.left.get, tail) else TyApp(term.right.get, tail)
    spines += (term -> MMap(tail -> WeakReference(sp)))
    sp
  }
  @inline final private def mkSpineCons1(term: Either[Term, Type], tail: Spine): Spine = {
    val sp = if (term.isLeft) App(term.left.get, tail) else TyApp(term.right.get, tail)
    myAssert(spines.contains(term))
    val inner = spines(term)
    inner += (tail -> WeakReference(sp))
    sp
  }

  final private def global[A <: TermImpl](t: A): A = {
    t._sharing = true
    t
  }

  final private def mkSpine(args: Seq[Term]): Spine = {
    var result: Spine = SNil
    var list = args.reverse
    while (list.nonEmpty) {
      val hd = list.head
      result = mkSpineCons(Left(hd), result)
      list = list.tail
    }
    result
  }
  final private def mkTySpine(args: Seq[Type]): Spine = {
    var result: Spine = SNil
    var list = args.reverse
    while (list.nonEmpty) {
      val hd = list.head
      result = mkSpineCons(Right(hd), result)
      list = list.tail
    }
    result
  }
  final private def mkGenSpine(args: Seq[Either[Term,Type]]): Spine = {
    var result: Spine = SNil
    var list = args.reverse
    while (list.nonEmpty) {
      val hd = list.head
      result = mkSpineCons(hd, result)
      list = list.tail
    }
    result
  }

  /////////////////////////////////////////////
  // Public visible term constructors
  /////////////////////////////////////////////
  final val local: TermFactory = new TermFactory {
    @inline final private def mkSpine(args: Seq[Term]): Spine = args.foldRight[Spine](SNil)({case (t,sp) => App(t, sp)})
    @inline final private def mkTySpine(args: Seq[Type]): Spine = args.foldRight[Spine](SNil)({case (t,sp) => TyApp(t, sp)})
    @inline final private def mkGenSpine(args: Seq[Either[Term, Type]]): Spine = args.foldRight(mkSpineNil)((termOrTy,sp) => termOrTy.fold(App(_,sp),TyApp(_,sp)))

    override final def mkAtom(id: Signature.Key)(implicit sig: Signature): Term = Root(Atom(id, sig(id)._ty), SNil)
    override final def mkAtom(id: Signature.Key, ty: Type): Term = Root(Atom(id, ty), SNil)
    override final def mkBound(t: Type, scope: Int): Term = Root(BoundIndex(t, scope), SNil)
    override final def mkInteger(n: BigInt): Term = Root(Integer(n), SNil)
    override final def mkRational(numerator: BigInt, denominator: BigInt): Term = Root(RationalNumber(numerator, denominator), SNil)
    override final def mkReal(wholePart: BigInt, decimalPart: BigInt, exponent: BigInt): Term = Root(RealNumber(wholePart, decimalPart, exponent), SNil)

    override final def mkTermApp(func: Term, arg: Term): Term = mkTermApp(func, Vector(arg))
    override final def mkTermApp(func: Term, args: Seq[Term]): Term = if (args.isEmpty)
      func else func match {
      case Root(h, SNil) => Root(h, mkSpine(args.toVector))
      case Root(h,sp)  => Root(h,sp ++ mkSpine(args.toVector))
      case Redex(r,sp) => Redex(r, sp ++ mkSpine(args.toVector))
      case other       => Redex(other, mkSpine(args.toVector))
    }
    override final def mkTermAbs(t: Type, body: Term): Term = TermAbstr(t, body)
    override final def mkTermAbs(ts: Seq[Type], body: Term): Term = ts.foldRight(body){case (ty, acc) => mkTermAbs(ty, acc)}

    override final def mkTypeApp(func: Term, arg: Type): Term = mkTypeApp(func, Vector(arg))
    override final def mkTypeApp(func: Term, args: Seq[Type]): Term = if (args.isEmpty)
      func else func match {
      case Root(h, SNil) => Root(h, mkTySpine(args.toVector))
      case Root(h,sp)  => Root(h,sp ++ mkTySpine(args.toVector))
      case Redex(r,sp) => Redex(r, sp ++ mkTySpine(args.toVector))
      case other       => Redex(other, mkTySpine(args.toVector))
    }
    override final def mkTypeAbs(body: Term): Term = TypeAbstr(body)

    override final def mkApp(func: Term, args: Seq[Either[Term, Type]]): Term = if (args.isEmpty)
      func else func match {
        case Root(h, SNil) => Root(h, mkGenSpine(args.toVector))
        case Root(h,sp)  => Root(h,sp ++ mkGenSpine(args.toVector))
        case Redex(r,sp) => Redex(r, sp ++ mkGenSpine(args.toVector))
        case other       => Redex(other, mkGenSpine(args.toVector))
      }
  }

  override final def mkAtom(id: Signature.Key)(implicit sig: Signature): TermImpl = mkRoot(mkAtom0(id, sig(id)._ty), SNil)
  override final def mkAtom(id: Signature.Key, ty: Type): TermImpl = mkRoot(mkAtom0(id, ty), SNil)
  override final def mkBound(typ: Type, scope: Int): TermImpl = mkRoot(mkBoundAtom(typ, scope), SNil)

  override final def mkInteger(n: BigInt): Term = mkRoot(Integer(n), SNil)
  override final def mkRational(numerator: BigInt, denominator: BigInt): Term = mkRoot(RationalNumber(numerator, denominator), SNil)
  override final def mkReal(wholePart: BigInt, decimalPart: BigInt, exponent: BigInt): Term = mkRoot(RealNumber(wholePart, decimalPart, exponent), SNil)

  override final def mkTermApp(func: Term, arg: Term): Term = mkTermApp(func, Vector(arg))
  override final def mkTermApp(func: Term, args: Seq[Term]): Term = if (args.isEmpty)
    func else func match {
      case Root(h, SNil) => mkRoot(h, mkSpine(args.toVector))
      case Root(h,sp)  => mkRoot(h,sp ++ mkSpine(args.toVector))
      case Redex(r,sp) => mkRedex(r, sp ++ mkSpine(args.toVector))
      case other       => mkRedex(other, mkSpine(args.toVector))
    }
  override final def mkTermAbs(typ: Type, body: Term): TermImpl = mkTermAbstr(typ, body)
  override final def mkTermAbs(typs: Seq[Type], body: Term): TermImpl = typs.foldRight(body.asInstanceOf[TermImpl]) {case (ty,acc) => mkTermAbstr(ty, acc) }

  override final def mkTypeApp(func: Term, arg: Type): TermImpl = mkTypeApp(func, Vector(arg))
  override final def mkTypeApp(func: Term, args: Seq[Type]): TermImpl  = if (args.isEmpty) func.asInstanceOf[TermImpl] else func match {
      case Root(h, SNil) => mkRoot(h, mkTySpine(args.toVector))
      case Root(h,sp)  => mkRoot(h,sp ++ mkTySpine(args.toVector))
      case Redex(r,sp) => mkRedex(r, sp ++ mkTySpine(args.toVector))
      case other       => mkRedex(other, mkTySpine(args.toVector))
    }

  override final def mkTypeAbs(body: Term): TermImpl = mkTypeAbstr(body)

  override final def mkApp(func: Term, args: Seq[Either[Term, Type]]): Term  = if (args.isEmpty)
    func else func match {
      case Root(h, SNil) => mkRoot(h, mkGenSpine(args.toVector))
      case Root(h,sp)  => mkRoot(h,sp ++ mkGenSpine(args.toVector))
      case Redex(r,sp) => mkRedex(r, sp ++ mkGenSpine(args.toVector))
      case other       => mkRedex(other, mkGenSpine(args.toVector))
    }

  /////////////////////////////////////////////
  // Further TermBank methods
  /////////////////////////////////////////////

  override final def insert(term: Term): Term = {
    if (Term.isLocal(term))
      insert0(term)
    else
      term
  }

  final protected[TermImpl] def insert0(localTerm: Term): TermImpl = {
    localTerm match {
      case Root(h, sp) => val sp2 = insertSpine0(sp)
        val h2 = h match {
          case BoundIndex(ty, scope) => mkBoundAtom(ty, scope)
          case Atom(id,ty) => mkAtom0(id, ty)
          case Integer(_) | RationalNumber(_, _) | RealNumber(_, _, _) => h
          case hc@HeadClosure(chd, s) => hc // TODO: do we need closures in bank?
        }
        global(mkRoot(h2, sp2))

      case Redex(rx, sp) => val sp2 = insertSpine0(sp)
        val rx2 = insert0(rx)
        global(mkRedex(rx2, sp2))

      case TermAbstr(ty, body) => val body2 = insert0(body)
        global(mkTermAbstr(ty, body2))

      case TypeAbstr(body) => val body2 = insert0(body)
        global(mkTypeAbstr(body2))
      case tc@TermClos(ct, s) => global(tc)
      case _ => throw new IllegalArgumentException("trying to insert a non-spine term to spine termbank")
    }
  }

  final protected def insertSpine0(sp: Spine): Spine = {
    sp match {
      case SNil => mkSpineNil
      case App(hd, tail) => val hd2 = insert0(hd)
                            val tail2 = insertSpine0(tail)
                            mkSpineCons(Left(hd2), tail2)
      case TyApp(ty, tail) => val tail2 = insertSpine0(tail)
                              mkSpineCons(Right(ty), tail2)
      case sc@SpineClos(csp, s) => sc
    }
  }

  override final def reset(): Unit = {
    boundAtoms.clear()
    symbolAtoms.clear()
    termAbstractions.clear()
    typeAbstractions.clear()
    roots.clear()
    redexes.clear()
    spines.clear()
  }

  /////////////////////////////////////////////
  // type checking
  /////////////////////////////////////////////
  /** Checks if a term is well-typed. Does does check whether free variables
    * are consistently typed. */
  @inline final protected[datastructures] def wellTyped(t: TermImpl): Boolean = wellTyped0(t, Map())

  @tailrec
  final private def wellTyped0(t: TermImpl, boundVars: Map[Int, Type]): Boolean = {
    import leo.modules.HOLSignature
    t match {
      case Root(hd, args) => hd match {
        case BoundIndex(typ0, scope) => if (boundVars.isDefinedAt(scope)) {
          if (boundVars(scope) == typ0) {
            // Bound indices cannot be polymorphic, and we assume that if they
            // contain type variables, they have been instantiated further above
            wellTypedArgCheck(t, typ0, args, boundVars, false)
          } else {leo.Out.trace(s"Application ${t.pretty} is ill-typed: The bound variable's type at head position does not correspond" +
            s"to its type declaration of the original binder."); false}
        } else true // assume free variables are consistently typed.
        case Atom(_, ty) => // atoms type can be polymorphic
          wellTypedArgCheck(t, ty, args, boundVars, true)
        case Integer(_) =>
          wellTypedArgCheck(t, HOLSignature.int, args, boundVars, false)
        case RationalNumber(_, _) =>
          wellTypedArgCheck(t, HOLSignature.rat, args, boundVars, false)
        case RealNumber(_, _, _) =>
          wellTypedArgCheck(t, HOLSignature.real, args, boundVars, false)
        case _ => throw new IllegalArgumentException("wellTyped0 on this head type currently not supported.")
      }
      case Redex(hd, args) => wellTypedArgCheck(hd, hd.ty, args,boundVars, true) && wellTyped0(hd.asInstanceOf[TermImpl], boundVars)
      case TermAbstr(ty, body) => wellTyped0(body.asInstanceOf[TermImpl],
        boundVars.map {case (scope, ty0) => (scope + 1, ty0) } + ((1, ty)))
      case TypeAbstr(body) => wellTyped0(body.asInstanceOf[TermImpl], boundVars)
      case TermClos(_, _) => wellTyped0(t.betaNormalize.asInstanceOf[TermImpl], boundVars)
    }
  }

  @tailrec
  final private def wellTypedArgCheck(term: Term, functionType: Type, args: Spine, boundVars: Map[Int, Type], canBePolyFunc: Boolean): Boolean = args match {
    case SNil => true
    case App(hd,tail) if functionType.isFunType =>
      if (functionType._funDomainType == hd.ty) {
        if (wellTyped0(hd.asInstanceOf[TermImpl], boundVars)) {
          wellTypedArgCheck(term, functionType.codomainType, tail, boundVars, canBePolyFunc)
        } else {
          leo.Out.trace(s"Application ${term.pretty} is ill-typed: The argument ${hd.pretty} is ill-typed.")
          false
        }
      } else {
        leo.Out.trace(s"Application ${term.pretty} is ill-typed: The head's parameter type ${functionType._funDomainType.pretty}" +
          s"does not correspond to the applied argument's type ${hd.ty.pretty}.")
        false
      }
    case App(_,_) => leo.Out.trace(s"Application ${term.pretty} is ill-typed: The head does not take" +
      s"parameters (${functionType.pretty}), but arguments (${args.pretty}) are applied."); false
    case TyApp(hd,tail) if functionType.isPolyType =>
      if (canBePolyFunc) {
        wellTypedArgCheck(term, functionType.instantiate(hd), tail, boundVars, canBePolyFunc)
      } else false
    case TyApp(_,_) => leo.Out.trace(s"Application ${term.pretty} is ill-typed: The head does not take type" +
      s"parameters, but type arguments are applied."); false
    case _ => leo.Out.trace(s"Application ${term.pretty} is ill-typed."); false
  }


  ////////////////////////////////////////////
  // TermImpl Deconstructors
  ////////////////////////////////////////////
  // we use these functions for referencing approriate unapply methods
  // for the extractor objects in class Term

  final protected[datastructures] def boundMatcher(t: Term): Option[(Type, Int)] = t match {
    case Root(BoundIndex(ty, scope), SNil) => Some((ty, scope))
    case _ => None
  }
  final protected[datastructures] def symbolMatcher(t: Term): Option[Signature.Key] = t match {
    case Root(Atom(k,_),SNil) => Some(k)
    case _ => None
  }
  final protected[datastructures] def integerMatcher(t: Term): Option[BigInt] = t match {
    case Root(Integer(n),SNil) => Some(n)
    case _ => None
  }
  final protected[datastructures] def rationalMatcher(t: Term): Option[(BigInt, BigInt)] = t match {
    case Root(RationalNumber(n, d),SNil) => Some((n,d))
    case _ => None
  }
  final protected[datastructures] def realMatcher(t: Term): Option[(BigInt, BigInt, BigInt)] = t match {
    case Root(RealNumber(w, d, e),SNil) => Some((w,d,e))
    case _ => None
  }
  final protected[datastructures] def appMatcher(t: Term): Option[(Term, Seq[Either[Term, Type]])] = t match {
    case Root(h, sp) => Some((h.toTerm, sp.asTerms))
    case Redex(expr, sp) => Some((expr, sp.asTerms))
    case _ => None
  }
  final protected[datastructures] def termAbstrMatcher(t: Term): Option[(Type,Term)] = t match {
    case TermAbstr(ty, body)      => Some((ty, body))
    case _ => None
  }
  final protected[datastructures] def typeAbstrMatcher(t: Term): Option[Term] = t match {
    case TypeAbstr(body)      => Some(body)
    case _ => None
  }


  ////////////////////////////////////////////
  // Utility, night be removed in the future
  ////////////////////////////////////////////
  @deprecated("headToTerm will be removed at some point, use Head#toTerm instead.", "1.5.X")
  implicit final def headToTerm(hd: Head): TermImpl = mkRoot(hd, mkSpineNil)
}
