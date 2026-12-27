package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.order.policy.OrderPolicyService;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.workflow.OrderWorkflowService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class OrderSubmissionTest {

    @SuppressWarnings("unchecked")
    private static OrderSubmission submission(JdbcTemplate db, AuthenticatedUserResolver actor) {
        return new OrderSubmission(
                db,
                actor,
                mock(OrderPreflight.class),
                mock(OrderFiles.class),
                mock(OrderWorkflowService.class),
                mock(ScopeRepository.class),
                mock(OrderDraftRepository.class),
                mock(ObjectCatalogService.class),
                mock(MonitoringAreaService.class),
                mock(OrderPolicyService.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancelEditRestoresSubmittedSnapshotAndMarksDraftConverted() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuthenticatedUserResolver actor = mock(AuthenticatedUserResolver.class);
        when(actor.getCurrentUserId()).thenReturn("cust-1");
        UUID draftId = UUID.randomUUID();
        String submittedBody = "{\"choices\":[],\"checklistRequests\":[]}";

        when(db.query(anyString(), any(RowMapper.class), eq("ord-1"), eq("cust-1"), eq(2L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(draftId);
                    when(rs.getString("status")).thenReturn("ACTIVE");
                    when(rs.getLong("version")).thenReturn(5L);
                    when(rs.getString("submitted_body")).thenReturn(submittedBody);
                    return List.of(mapper.mapRow(rs, 0));
                });

        var res = submission(db, actor).cancelEdit("ord-1", 2L).getData();

        assertEquals(draftId, res.id());
        assertEquals(6L, res.version());
        verify(db).update(contains("set status='CONVERTED'"), eq(submittedBody), eq(submittedBody), eq(draftId));
    }

    @Test
    @SuppressWarnings("unchecked")
    void editReopensEvenActiveDirtyDraftFromSubmittedSnapshot() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuthenticatedUserResolver actor = mock(AuthenticatedUserResolver.class);
        when(actor.getCurrentUserId()).thenReturn("cust-1");
        UUID draftId = UUID.randomUUID();
        String submittedBody = "{\"choices\":[],\"checklistRequests\":[]}";

        when(db.query(anyString(), any(RowMapper.class), eq("ord-1"), eq("cust-1"), eq(2L)))
                .thenAnswer(inv -> {
                    RowMapper<?> mapper = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(draftId);
                    when(rs.getString("status")).thenReturn("ACTIVE");
                    when(rs.getLong("version")).thenReturn(7L);
                    when(rs.getString("submitted_body")).thenReturn(submittedBody);
                    return List.of(mapper.mapRow(rs, 0));
                });

        var res = submission(db, actor).edit("ord-1", 2L).getData();

        assertEquals(draftId, res.id());
        assertEquals(8L, res.version());
        verify(db).update(contains("set status='ACTIVE'"), eq(submittedBody), eq(submittedBody), eq(draftId));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancelEditThrowsConflictWhenOrderCannotBeEdited() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuthenticatedUserResolver actor = mock(AuthenticatedUserResolver.class);
        when(actor.getCurrentUserId()).thenReturn("cust-1");
        when(db.query(anyString(), any(RowMapper.class), eq("ord-1"), eq("cust-1"), eq(0L)))
                .thenReturn(List.of());

        ApiException ex = assertThrows(
                ApiException.class,
                () -> submission(db, actor).cancelEdit("ord-1", 0L));
        assertEquals(ErrorCode.CONCURRENT_UPDATE, ex.getErrorCode());
    }
}
