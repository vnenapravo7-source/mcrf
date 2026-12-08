package org.mcrf.client

/** One shared speed for heading and body transitions; the original timing remains 1x. */
internal object GlitchAnimationSpeed {
    const val KEY="appearanceGlitchSpeedPercent"
    const val DEFAULT=100
    const val MIN=50
    const val MAX=200
    fun normalized(percent:Int)=percent.coerceIn(MIN,MAX)
    fun duration(percent:Int)=560L*DEFAULT/normalized(percent)
}
