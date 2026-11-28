package ru.nto.individual

import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.time.LocalDateTime

@SpringBootTest
class TaskVerificationTest {
    @Autowired lateinit var read: PassReadService
    @Autowired lateinit var status: PassStatusService
    @Autowired lateinit var revoke: PassRevokeService
    @Autowired lateinit var clock: ScenarioClock
    @Autowired lateinit var jdbc: JdbcTemplate

    private val base = LocalDateTime.parse("2026-10-14T12:00:00")

    @BeforeEach
    fun prepare() {
        jdbc.execute("truncate scan, pass, visitor")
        jdbc.update("insert into visitor values (42,'Тестовый посетитель',null)")
        jdbc.update("insert into visitor values (43,'Второй', 'ООО Рога')")
        jdbc.update(
            "insert into pass values (17,42,'TEST-QR',?,?,2,null)",
            base.minusHours(1), base.plusHours(1)
        )
        clock.fix(base.atZone(clock.zone).toInstant())
    }

    @AfterEach
    fun restoreClock() {
        clock.fix(null)
    }

    // B1
    @Test
    fun `B1 returns full pass details with nested visitor`() {
        val dto = read.getById(17)
        assertEquals(17L, dto.id)
        assertEquals("TEST-QR", dto.qrCode)
        assertEquals(base.minusHours(1), dto.validFrom)
        assertEquals(base.plusHours(1), dto.validTo)
        assertEquals(2, dto.maxEntries)
        assertNull(dto.revokedAt)
        assertEquals(42L, dto.visitor.id)
        assertEquals("Тестовый посетитель", dto.visitor.fullName)
        assertNull(dto.visitor.organization)
    }

    @Test
    fun `B1 preserves organization when present`() {
        jdbc.update(
            "insert into pass values (18,43,'QR2',?,?,1,null)",
            base.minusHours(1), base.plusHours(1)
        )
        val dto = read.getById(18)
        assertEquals("ООО Рога", dto.visitor.organization)
    }

    @Test
    fun `B1 throws when pass not found`() {
        assertThrows(PassNotFoundException::class.java) { read.getById(999) }
    }

    @Test
    fun `B1 does not modify database`() {
        val beforePass = jdbc.queryForMap("select * from pass where id=17")
        val beforeVisitor = jdbc.queryForMap("select * from visitor where id=42")
        read.getById(17)
        assertEquals(beforePass, jdbc.queryForMap("select * from pass where id=17"))
        assertEquals(beforeVisitor, jdbc.queryForMap("select * from visitor where id=42"))
    }

    // B2
    @Test
    fun `B2 ACTIVE when valid and under limit`() {
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 BLOCKED when revoked`() {
        jdbc.update("update pass set revoked_at=? where id=17", base.minusMinutes(5))
        assertEquals(PassStatus.BLOCKED, status.status(17))
    }

    @Test
    fun `B2 NOT_STARTED when before validFrom`() {
        clock.fix(base.minusHours(2).atZone(clock.zone).toInstant())
        assertEquals(PassStatus.NOT_STARTED, status.status(17))
    }

    @Test
    fun `B2 EXPIRED when after validTo`() {
        clock.fix(base.plusHours(2).atZone(clock.zone).toInstant())
        assertEquals(PassStatus.EXPIRED, status.status(17))
    }

    @Test
    fun `B2 boundaries are inclusive - validFrom`() {
        clock.fix(base.minusHours(1).atZone(clock.zone).toInstant())
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 boundaries are inclusive - validTo`() {
        clock.fix(base.plusHours(1).atZone(clock.zone).toInstant())
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 EXHAUSTED when entries reach maxEntries`() {
        jdbc.update("insert into scan values (1,17,?,'entry')", base.minusMinutes(10))
        jdbc.update("insert into scan values (2,17,?,'entry')", base.minusMinutes(5))
        assertEquals(PassStatus.EXHAUSTED, status.status(17))
    }

    @Test
    fun `B2 counts only entry scans`() {
        jdbc.update("insert into scan values (1,17,?,'entry')", base.minusMinutes(10))
        jdbc.update("insert into scan values (2,17,?,'exit')", base.minusMinutes(5))
        jdbc.update("insert into scan values (3,17,?,'exit')", base.minusMinutes(4))
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 ignores scans after current time`() {
        jdbc.update("insert into scan values (1,17,?,'entry')", base.minusMinutes(10))
        jdbc.update("insert into scan values (2,17,?,'entry')", base.plusMinutes(5))
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 ignores scans of other passes`() {
        jdbc.update(
            "insert into pass values (18,43,'QR2',?,?,2,null)",
            base.minusHours(1), base.plusHours(1)
        )
        jdbc.update("insert into scan values (1,18,?,'entry')", base.minusMinutes(10))
        jdbc.update("insert into scan values (2,18,?,'entry')", base.minusMinutes(5))
        assertEquals(PassStatus.ACTIVE, status.status(17))
    }

    @Test
    fun `B2 BLOCKED has priority over other states`() {
        jdbc.update("update pass set revoked_at=? where id=17", base.minusMinutes(5))
        // even if expired by time, should be BLOCKED
        clock.fix(base.plusHours(2).atZone(clock.zone).toInstant())
        assertEquals(PassStatus.BLOCKED, status.status(17))
    }

    @Test
    fun `B2 throws when pass not found`() {
        assertThrows(PassNotFoundException::class.java) { status.status(999) }
    }

    @Test
    fun `B2 reads clock once per call`() {
        val before = clock.readCount()
        status.status(17)
        val reads = clock.readCount() - before
        assertEquals(1L, reads, "Clock should be read exactly once per status() call")
    }

    @Test
    fun `B2 does not modify database`() {
        val beforePass = jdbc.queryForMap("select * from pass where id=17")
        val beforeScans = jdbc.queryForList("select * from scan order by id")
        status.status(17)
        assertEquals(beforePass, jdbc.queryForMap("select * from pass where id=17"))
        assertEquals(beforeScans, jdbc.queryForList("select * from scan order by id"))
    }

    // B3
    @Test
    fun `B3 revokes pass and sets truncated time`() {
        clock.fix(base.plusNanos(987_654_321).atZone(clock.zone).toInstant())
        val dto = revoke.revoke(17)
        assertEquals(17L, dto.id)
        assertEquals(base, dto.revokedAt)
        val stored = jdbc.queryForObject("select revoked_at from pass where id=17", LocalDateTime::class.java)
        assertEquals(base, stored)
    }

    @Test
    fun `B3 repeated revoke returns original time`() {
        val first = revoke.revoke(17)
        clock.fix(base.plusHours(2).atZone(clock.zone).toInstant())
        val second = revoke.revoke(17)
        assertEquals(first.revokedAt, second.revokedAt)
        val stored = jdbc.queryForObject("select revoked_at from pass where id=17", LocalDateTime::class.java)
        assertEquals(first.revokedAt, stored)
    }

    @Test
    fun `B3 can revoke not started pass`() {
        jdbc.update("insert into pass values (20,42,'QR-NS',?,?,1,null)", base.plusHours(1), base.plusHours(2))
        val dto = revoke.revoke(20)
        assertEquals(base, dto.revokedAt)
    }

    @Test
    fun `B3 can revoke expired pass`() {
        jdbc.update("insert into pass values (21,42,'QR-EX',?,?,1,null)", base.minusHours(3), base.minusHours(2))
        val dto = revoke.revoke(21)
        assertEquals(base, dto.revokedAt)
    }

    @Test
    fun `B3 can revoke exhausted pass`() {
        jdbc.update("insert into scan values (1,17,?,'entry')", base.minusMinutes(10))
        jdbc.update("insert into scan values (2,17,?,'entry')", base.minusMinutes(5))
        assertEquals(PassStatus.EXHAUSTED, status.status(17))
        val dto = revoke.revoke(17)
        assertEquals(base, dto.revokedAt)
    }

    @Test
    fun `B3 throws when pass not found`() {
        assertThrows(PassNotFoundException::class.java) { revoke.revoke(999) }
    }

    @Test
    fun `B3 does not change other pass fields or scan records`() {
        jdbc.update("insert into scan values (1,17,?,'entry')", base.minusMinutes(10))
        val passBefore = jdbc.queryForMap("select id, visitor_id, qr_code, valid_from, valid_to, max_entries from pass where id=17")
        val scansBefore = jdbc.queryForList("select * from scan order by id")
        revoke.revoke(17)
        val passAfter = jdbc.queryForMap("select id, visitor_id, qr_code, valid_from, valid_to, max_entries from pass where id=17")
        val scansAfter = jdbc.queryForList("select * from scan order by id")
        assertEquals(passBefore, passAfter)
        assertEquals(scansBefore, scansAfter)
    }
}
