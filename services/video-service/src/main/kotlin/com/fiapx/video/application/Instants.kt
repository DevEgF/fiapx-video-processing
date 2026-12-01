package com.fiapx.video.application

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/** O instante do relógio com precisão de milissegundos, como o banco e os eventos o guardam. */
internal fun now(clock: Clock): Instant = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS)
