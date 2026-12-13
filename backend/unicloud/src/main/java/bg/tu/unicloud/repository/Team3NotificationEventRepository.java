package bg.tu.unicloud.repository;

import bg.tu.unicloud.model.Team3NotificationEvent;
import bg.tu.unicloud.model.Team3NotificationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface Team3NotificationEventRepository extends JpaRepository<Team3NotificationEvent, UUID> {

    @Query("""
            SELECT event
            FROM Team3NotificationEvent event
            WHERE event.status = bg.tu.unicloud.model.Team3NotificationStatus.PENDING
            ORDER BY event.occurredAt
            """)
    Page<Team3NotificationEvent> findDispatchableEvents(Pageable pageable);

    long countByStatus(Team3NotificationStatus status);
}
