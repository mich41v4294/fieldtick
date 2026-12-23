package app.fieldtick.audiopulse

/** Runs [signal] through a processor for [seconds] and collects the intervals. */
class Run(val sampleRate: Int, val config: AudioPulseConfig, val signal: SyntheticSignal) {
    val intervals = ArrayList<IntervalResult>()
    val processor = AudioPulseProcessor(sampleRate, config) { intervals += it }
    private val buf = FloatArray(sampleRate / 100) // 10 ms blocks, like AudioRecord reads

    /** Optional hook per block (closed-loop tests): called after each block with the processor. */
    var afterBlock: (AudioPulseProcessor) -> Unit = {}

    fun seconds(s: Double): Run {
        val blocks = (s * 100).toInt()
        repeat(blocks) {
            signal.fill(buf)
            processor.process(buf, buf.size)
            afterBlock(processor)
        }
        return this
    }

    val counts: Long get() = intervals.sumOf { it.counts }
    val liveS: Double get() = intervals.sumOf { it.liveFrames }.toDouble() / sampleRate
    val durationS: Double get() = intervals.sumOf { it.frames }.toDouble() / sampleRate

    /** Dead-time-corrected rate over the whole run (pooled counts, one correction). */
    val correctedCps: Double? get() = DeadTime.correct(counts / liveS, processor.deadTimeS, config.deadTimeModel)

    fun rejects(r: RejectReason): Long = processor.totalRejects(r)
}

fun pct(a: Double, b: Double) = (a - b) / b * 100
