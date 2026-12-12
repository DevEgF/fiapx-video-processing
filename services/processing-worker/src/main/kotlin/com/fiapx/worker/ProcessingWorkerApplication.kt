package com.fiapx.worker

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class ProcessingWorkerApplication

fun main(args: Array<String>) {
	runApplication<ProcessingWorkerApplication>(*args)
}
