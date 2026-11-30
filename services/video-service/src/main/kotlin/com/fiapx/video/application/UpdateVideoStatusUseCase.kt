package com.fiapx.video.application

import com.fiapx.video.domain.ProcessingCompleted
import com.fiapx.video.domain.ProcessingFailed
import com.fiapx.video.domain.ProcessingStarted
import com.fiapx.video.domain.StatusEvent
import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.TransitionResult
import com.fiapx.video.domain.VideoRepository
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Leva um evento do worker ao estado do vídeo: `started` → `PROCESSING`, `completed` → `COMPLETED` com o zip e a
 * contagem de frames, `failed` → `FAILED` com o motivo. A regra das transições é do [StatusTransition] e a atomicidade é do
 * repositório (atualização condicional): evento repetido, atrasado ou fora de ordem dá [TransitionResult.IGNORED].
 */
class UpdateVideoStatusUseCase(private val videos: VideoRepository, private val clock: Clock) {

	fun apply(event: StatusEvent): TransitionResult {
		val transition = when (event) {
			is ProcessingStarted -> StatusTransition.Started
			is ProcessingCompleted -> StatusTransition.Completed(event.zipKey, event.frameCount)
			is ProcessingFailed -> StatusTransition.Failed(event.reason)
		}
		return videos.applyTransition(event.videoId, transition, now(clock))
	}
}

internal fun now(clock: Clock): Instant = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS)
