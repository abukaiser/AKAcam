package com.abukaiser.akacam

internal fun isoOptions(minimum: Int, maximum: Int): List<Int> =
    (listOf(minimum, maximum) + listOf(50,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,3200,6400,12800,25600))
        .filter { it in minimum..maximum }.distinct().sorted()

internal fun shutterOptions(minimum: Long, maximum: Long): List<Long> {
    // Limit exposed choices to one second to keep preview responsive, unless the hardware minimum is slower.
    val upper = maxOf(minimum, minOf(maximum, 1_000_000_000L))
    return (listOf(minimum, upper) + listOf(8000,4000,2000,1000,500,250,125,100,60,50,30,15,8,4,2,1).map { 1_000_000_000L / it })
        .filter { it in minimum..upper }.distinct().sorted()
}
