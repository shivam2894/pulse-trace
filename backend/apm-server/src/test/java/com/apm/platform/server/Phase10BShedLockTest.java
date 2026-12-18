package com.apm.platform.server;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("pgtest")
class Phase10BShedLockTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private LockProvider lockProvider;

    @Test
    void twoIndependentInstancesCoordinateLocksExpireSafelyAndAllowConcurrentJobs() throws Exception {
        // Instance A (Spring bean LockProvider) and Instance B (independent JdbcTemplateLockProvider)
        LockProvider instanceA = lockProvider;
        LockProvider instanceB = new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(new JdbcTemplate(dataSource))
                        .usingDbTime()
                        .build()
        );

        String job1 = "p10b_job1_" + UUID.randomUUID().toString().substring(0, 8);
        String job2 = "p10b_job2_" + UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();

        LockConfiguration cfg1 = new LockConfiguration(now, job1, Duration.ofSeconds(10), Duration.ofMillis(100));
        Optional<SimpleLock> lockA = instanceA.lock(cfg1);
        assertTrue(lockA.isPresent(), "Instance A should acquire lock");

        // Instance B must skip execution while Instance A holds job1 lock
        Optional<SimpleLock> lockB = instanceB.lock(new LockConfiguration(Instant.now(), job1, Duration.ofSeconds(10), Duration.ofMillis(100)));
        assertTrue(lockB.isEmpty(), "Instance B must NOT acquire lock held by Instance A");

        // Independent job2 CAN be acquired concurrently by Instance B
        Optional<SimpleLock> lockBJob2 = instanceB.lock(new LockConfiguration(Instant.now(), job2, Duration.ofSeconds(10), Duration.ofMillis(100)));
        assertTrue(lockBJob2.isPresent(), "Independent job2 should run concurrently");
        lockBJob2.get().unlock();

        // Simulate crash (no unlock) with short lockAtMostFor -> expires safely
        lockA.get().unlock();
        String crashJob = "p10b_crash_" + UUID.randomUUID().toString().substring(0, 8);
        Optional<SimpleLock> crashLock = instanceA.lock(
                new LockConfiguration(Instant.now(), crashJob, Duration.ofMillis(500), Duration.ofMillis(50)));
        assertTrue(crashLock.isPresent());
        // Do NOT unlock; wait for expiry
        Thread.sleep(700);
        Optional<SimpleLock> recoveredLock = instanceB.lock(
                new LockConfiguration(Instant.now(), crashJob, Duration.ofSeconds(5), Duration.ofMillis(50)));
        assertTrue(recoveredLock.isPresent(), "Lock must expire after unexpected process termination");
        recoveredLock.get().unlock();
    }
}
