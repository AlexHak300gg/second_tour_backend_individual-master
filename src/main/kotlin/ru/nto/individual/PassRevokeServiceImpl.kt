package ru.nto.individual

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

@Service
class PassRevokeServiceImpl(private val passes: PassRepository, private val clock: Clock) : PassRevokeService {
    @Transactional
    override fun revoke(passId: Long): PassRevokeDto {
        val pass = passes.findById(passId)
            .orElseThrow { PassNotFoundException() }

        if (pass.revokedAt != null) {
            return PassRevokeDto(id = pass.id, revokedAt = pass.revokedAt!!)
        }

        val revokedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS)
        pass.revokedAt = revokedAt
        passes.save(pass)

        return PassRevokeDto(id = pass.id, revokedAt = revokedAt)
    }
}
