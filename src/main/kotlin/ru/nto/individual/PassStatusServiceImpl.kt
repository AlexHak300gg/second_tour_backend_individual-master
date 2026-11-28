package ru.nto.individual

import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

@Service
class PassStatusServiceImpl(private val passes: PassRepository, private val scans: ScanRepository, private val clock: Clock) : PassStatusService {
    override fun status(passId: Long): PassStatus {
        val pass = passes.findById(passId)
            .orElseThrow { PassNotFoundException() }

        val now = clock.instant().atZone(clock.zone).toLocalDateTime()

        // 1. Время отзыва задано — BLOCKED
        if (pass.revokedAt != null) {
            return PassStatus.BLOCKED
        }

        // 2. Текущее время раньше validFrom — NOT_STARTED
        if (now.isBefore(pass.validFrom)) {
            return PassStatus.NOT_STARTED
        }

        // 3. Текущее время позже validTo — EXPIRED
        if (now.isAfter(pass.validTo)) {
            return PassStatus.EXPIRED
        }

        // 4. Число входов не меньше maxEntries — EXHAUSTED
        val entryCount = scans.countByPassIdAndDirectionAndScannedAtLessThanEqual(
            passId, "entry", now
        )
        if (entryCount >= pass.maxEntries) {
            return PassStatus.EXHAUSTED
        }

        // 5. Иначе — ACTIVE
        return PassStatus.ACTIVE
    }
}
