package io.github.marlboro62.obd2ha.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

class FormulaException(message: String) : Exception(message)

/**
 * Formule d'un PID, dans la syntaxe de Torque.
 *
 * A, B… Z, AA, AB… désignent les octets de la réponse. Opérateurs : + - * / % ^ (puissance), & | << >>.
 * Fonctions : SIGNED, ABS, INT, SQRT, LOG, LOG10, MIN, MAX, BIT(A;0). Un bit s'écrit aussi {A:0}.
 */
class Formula private constructor(private val root: Node) {

    private fun interface Node { fun eval(bytes: IntArray): Double }

    /** Valeur calculée, ou null si la réponse est trop courte ou le résultat inutilisable. */
    fun eval(bytes: IntArray): Double? = try {
        root.eval(bytes).takeIf { it.isFinite() }
    } catch (e: FormulaException) {
        null
    }

    private class Parser(text: String) {
        private val s = text.uppercase().filterNot { it.isWhitespace() }
        private var i = 0

        fun parse(): Node {
            if (s.isEmpty()) throw FormulaException("formule vide")
            val n = or()
            if (i != s.length) throw FormulaException("« ${s.substring(i).take(12)} » non reconnu")
            return n
        }

        private fun eat(t: String): Boolean = s.startsWith(t, i).also { if (it) i += t.length }
        private fun need(t: String) { if (!eat(t)) throw FormulaException("« $t » attendu") }

        private fun or(): Node {
            var l = and()
            while (eat("|")) { val a = l; val b = and(); l = Node { (a.eval(it).toLong() or b.eval(it).toLong()).toDouble() } }
            return l
        }

        private fun and(): Node {
            var l = shift()
            while (eat("&")) { val a = l; val b = shift(); l = Node { (a.eval(it).toLong() and b.eval(it).toLong()).toDouble() } }
            return l
        }

        private fun shift(): Node {
            var l = sum()
            while (true) {
                val a = l
                l = when {
                    eat("<<") -> { val b = sum(); Node { (a.eval(it).toLong() shl b.eval(it).toInt()).toDouble() } }
                    eat(">>") -> { val b = sum(); Node { (a.eval(it).toLong() shr b.eval(it).toInt()).toDouble() } }
                    else -> return l
                }
            }
        }

        private fun sum(): Node {
            var l = product()
            while (true) {
                val a = l
                l = when {
                    eat("+") -> { val b = product(); Node { a.eval(it) + b.eval(it) } }
                    eat("-") -> { val b = product(); Node { a.eval(it) - b.eval(it) } }
                    else -> return l
                }
            }
        }

        private fun product(): Node {
            var l = unary()
            while (true) {
                val a = l
                l = when {
                    eat("*") -> { val b = unary(); Node { a.eval(it) * b.eval(it) } }
                    eat("/") -> { val b = unary(); Node { a.eval(it) / b.eval(it) } }
                    eat("%") -> { val b = unary(); Node { a.eval(it) % b.eval(it) } }
                    else -> return l
                }
            }
        }

        private fun unary(): Node = when {
            eat("-") -> { val n = unary(); Node { -n.eval(it) } }
            eat("+") -> unary()
            else -> {
                val base = atom()
                if (eat("^")) { val e = unary(); Node { base.eval(it).pow(e.eval(it)) } } else base
            }
        }

        private fun atom(): Node {
            if (i >= s.length) throw FormulaException("formule incomplète")
            if (eat("(")) { val n = or(); need(")"); return n }
            if (eat("{")) {
                val octet = byteRef(word()); need(":"); val bit = number().toInt(); need("}")
                return Node { ((octet.eval(it).toInt() shr bit) and 1).toDouble() }
            }
            if (s[i].isDigit() || s[i] == '.') { val v = number(); return Node { v } }
            val w = word()
            if (w.isEmpty()) throw FormulaException("« ${s[i]} » non reconnu")
            return if (eat("(")) function(w) else byteRef(w)
        }

        private fun number(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw FormulaException("nombre invalide")
        }

        private fun word(): String {
            val start = i
            while (i < s.length && s[i] in 'A'..'Z') i++
            val w = s.substring(start, i)
            // LOG10 est la seule fonction avec un chiffre
            if (w == "LOG" && s.startsWith("10(", i)) { i += 2; return "LOG10" }
            return w
        }

        private fun byteRef(w: String): Node {
            if (w.length !in 1..2) throw FormulaException("« $w » non pris en charge")
            val index = if (w.length == 1) w[0] - 'A' else (w[0] - 'A' + 1) * 26 + (w[1] - 'A')
            return Node { if (index < it.size) it[index].toDouble() else throw FormulaException("réponse trop courte") }
        }

        private fun function(name: String): Node {
            val args = mutableListOf<Node>()
            if (!eat(")")) {
                do args += or() while (eat(",") || eat(";") || eat(":"))
                need(")")
            }
            fun n(count: Int) { if (args.size != count) throw FormulaException("$name attend $count valeur(s)") }
            return when (name) {
                "SIGNED" -> { n(1); val a = args[0]; Node { val v = a.eval(it); if (v > 127) v - 256 else v } }
                "ABS" -> { n(1); val a = args[0]; Node { abs(a.eval(it)) } }
                "INT" -> { n(1); val a = args[0]; Node { a.eval(it).toLong().toDouble() } }
                "SQRT" -> { n(1); val a = args[0]; Node { sqrt(a.eval(it)) } }
                "LOG" -> { n(1); val a = args[0]; Node { ln(a.eval(it)) } }
                "LOG10" -> { n(1); val a = args[0]; Node { log10(a.eval(it)) } }
                "MIN" -> { n(2); Node { min(args[0].eval(it), args[1].eval(it)) } }
                "MAX" -> { n(2); Node { max(args[0].eval(it), args[1].eval(it)) } }
                "BIT" -> { n(2); Node { ((args[0].eval(it).toLong() shr args[1].eval(it).toInt()) and 1L).toDouble() } }
                else -> throw FormulaException("fonction $name non prise en charge")
            }
        }
    }

    companion object {
        /** @throws FormulaException si la formule n'est pas comprise. */
        fun parse(text: String): Formula = Formula(Parser(text).parse())

        /** Explication de l'erreur, ou null si la formule est correcte. */
        fun problem(text: String): String? = try { parse(text); null } catch (e: FormulaException) { e.message }
    }
}
