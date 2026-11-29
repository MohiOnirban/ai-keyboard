package com.kothakeys.keyboard

import java.io.File
import kotlin.math.abs

/** Host replay of the production tap resolver; no Android framework or IME mocks. */
fun main(args: Array<String>) {
    val language = File(args[0]).useLines { TouchLanguage(it) }
    val keyboards = mutableMapOf<String, MutableList<TouchKey>>()
    val model = TouchCalibration()
    val typedContext = args.getOrNull(2) == "--typed-context"
    var contextualWord = ""
    var personalizedWord = ""
    val elapsed = mutableListOf<Long>()
    val output = System.out.bufferedWriter()
    File(args[1]).forEachLine { line ->
        val fields = line.split('\t')
        val layout = fields[1]
        if (fields[0] == "key") {
            keyboards.getOrPut(layout) { mutableListOf() }.add(
                TouchKey(fields[2], fields[3].toFloat(), fields[4].toFloat(), fields[5].toFloat(), fields[6].toFloat()))
        } else {
            val keys = keyboards.getValue(layout)
            val x = fields[6].toFloat()
            val y = fields[7].toFloat()
            val literal = keys.firstOrNull { abs(x-it.x) < it.width/2 && abs(y-it.y) < it.height/2 }
            // UI adapters preserve controls and hand touches only from letter cells to the decoder.
            val wordStart = fields[4] == "-"
            if (wordStart) {
                contextualWord = ""
                personalizedWord = ""
            }
            val reference = fields[4].takeUnless { wordStart }.orEmpty()
            val begin = System.nanoTime()
            val prior = language.after(fields[3], if (typedContext) personalizedWord else reference)
            val chosen = if (literal == null) null else model.choose(x, y, keys, prior, layout)
            elapsed += System.nanoTime() - begin
            if (fields[0] == "train") {
                keys.find { it.label == chosen }?.let { model.observe(layout, it, x, y) }
            } else {
                val geom = if (literal == null) null else model.choose(x, y, keys)
                val contextualPrior = if (typedContext) language.after(fields[3], contextualWord) else prior
                val ctx = if (literal == null) null else model.choose(x, y, keys, contextualPrior)
                if (typedContext) {
                    contextualWord += ctx.orEmpty()
                    personalizedWord += chosen.orEmpty()
                }
                output.appendLine(listOf(fields[2],fields[5],literal?.label,geom,ctx,chosen).joinToString("\t") { it ?: "-" })
            }
        }
    }
    output.flush()
    elapsed.sort()
    System.err.println("p50_ns=" + elapsed[elapsed.size/2] + " p95_ns=" + elapsed[elapsed.size*95/100] +
        " p99_ns=" + elapsed[elapsed.size*99/100] + " profile_bytes=" + model.encode().toByteArray().size)
}
