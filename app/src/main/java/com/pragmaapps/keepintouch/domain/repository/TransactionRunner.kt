package com.pragmaapps.keepintouch.domain.repository

/**
 * Runs several repository writes as one all-or-nothing unit. Production uses a Room transaction;
 * if the block throws, every write inside it is rolled back.
 */
interface TransactionRunner {
    suspend fun <T> run(block: suspend () -> T): T
}
