package ru.nto.individual

import org.springframework.stereotype.Service

@Service
class PassReadServiceImpl(private val passes: PassRepository) : PassReadService {
    override fun getById(passId: Long): PassDetailsDto {
        val pass = passes.findById(passId)
            .orElseThrow { PassNotFoundException() }

        return PassDetailsDto(
            id = pass.id,
            qrCode = pass.qrCode,
            validFrom = pass.validFrom,
            validTo = pass.validTo,
            maxEntries = pass.maxEntries,
            revokedAt = pass.revokedAt,
            visitor = VisitorDto(
                id = pass.visitor.id,
                fullName = pass.visitor.fullName,
                organization = pass.visitor.organization
            )
        )
    }
}
