package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.workflow.port.out.WorkflowTaskInboxPort.ActiveTaskSnapshot;
import java.util.Date;
import java.util.List;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FlowableWorkflowTaskInboxAdapterTest {

    private static final String ASSIGNEE = "user-1";

    private TaskService taskService;
    private FlowableWorkflowTaskInboxAdapter adapter;

    @BeforeEach
    void setUp() {
        taskService = mock(TaskService.class);
        adapter = new FlowableWorkflowTaskInboxAdapter(taskService);
    }

    @Test
    void findActiveAssignedTo_usesNativeListPageAndCount_notFullList() {
        TaskQuery countQuery = mock(TaskQuery.class);
        when(countQuery.taskAssignee(ASSIGNEE)).thenReturn(countQuery);
        when(countQuery.active()).thenReturn(countQuery);
        when(countQuery.count()).thenReturn(137L);
        TaskQuery listQuery = freshListQuery();
        when(taskService.createTaskQuery()).thenReturn(countQuery, listQuery);

        PageQuery query = PageQuery.of(1, 20);
        PageResult<ActiveTaskSnapshot> page = adapter.findActiveAssignedTo(ASSIGNEE, query);

        assertThat(page.totalElements()).isEqualTo(137);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(20);
        verify(countQuery, org.mockito.Mockito.never()).listPage(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void findActiveAssignedTo_mapsTaskFieldsAndDefaultsBlankName() {
        TaskQuery countQuery = mock(TaskQuery.class);
        when(countQuery.taskAssignee(ASSIGNEE)).thenReturn(countQuery);
        when(countQuery.active()).thenReturn(countQuery);
        when(countQuery.count()).thenReturn(1L);

        TaskQuery listQuery = mock(TaskQuery.class);
        when(listQuery.taskAssignee(ASSIGNEE)).thenReturn(listQuery);
        when(listQuery.active()).thenReturn(listQuery);
        when(listQuery.orderByTaskCreateTime()).thenReturn(listQuery);
        when(listQuery.desc()).thenReturn(listQuery);
        Task task = mock(Task.class);
        when(task.getId()).thenReturn("task-1");
        when(task.getName()).thenReturn(null);
        when(task.getAssignee()).thenReturn(ASSIGNEE);
        when(task.getCreateTime()).thenReturn(new Date(0));
        when(task.getProcessInstanceId()).thenReturn("pi-1");
        when(listQuery.listPage(20, 20)).thenReturn(List.of(task));

        when(taskService.createTaskQuery()).thenReturn(countQuery, listQuery);

        PageResult<ActiveTaskSnapshot> page = adapter.findActiveAssignedTo(ASSIGNEE, PageQuery.of(1, 20));

        assertThat(page.content()).hasSize(1);
        ActiveTaskSnapshot snapshot = page.content().getFirst();
        assertThat(snapshot.taskId()).isEqualTo("task-1");
        assertThat(snapshot.name()).isEmpty();
        assertThat(snapshot.processInstanceId()).isEqualTo("pi-1");
    }

    @Test
    void findActiveAssignedTo_mapsFormKeyFromTask() {
        TaskQuery countQuery = mock(TaskQuery.class);
        when(countQuery.taskAssignee(ASSIGNEE)).thenReturn(countQuery);
        when(countQuery.active()).thenReturn(countQuery);
        when(countQuery.count()).thenReturn(1L);

        TaskQuery listQuery = mock(TaskQuery.class);
        when(listQuery.taskAssignee(ASSIGNEE)).thenReturn(listQuery);
        when(listQuery.active()).thenReturn(listQuery);
        when(listQuery.orderByTaskCreateTime()).thenReturn(listQuery);
        when(listQuery.desc()).thenReturn(listQuery);
        Task task = mock(Task.class);
        when(task.getId()).thenReturn("task-1");
        when(task.getName()).thenReturn("Task");
        when(task.getAssignee()).thenReturn(ASSIGNEE);
        when(task.getCreateTime()).thenReturn(new Date(0));
        when(task.getProcessInstanceId()).thenReturn("pi-1");
        when(task.getFormKey()).thenReturn("dossier-fields");
        when(listQuery.listPage(20, 20)).thenReturn(List.of(task));

        when(taskService.createTaskQuery()).thenReturn(countQuery, listQuery);

        PageResult<ActiveTaskSnapshot> page = adapter.findActiveAssignedTo(ASSIGNEE, PageQuery.of(1, 20));

        assertThat(page.content().getFirst().formKey()).isEqualTo("dossier-fields");
    }

    @Test
    void findActiveAssignedTo_taskWithoutFormKey_mapsToNull() {
        TaskQuery countQuery = mock(TaskQuery.class);
        when(countQuery.taskAssignee(ASSIGNEE)).thenReturn(countQuery);
        when(countQuery.active()).thenReturn(countQuery);
        when(countQuery.count()).thenReturn(1L);

        TaskQuery listQuery = mock(TaskQuery.class);
        when(listQuery.taskAssignee(ASSIGNEE)).thenReturn(listQuery);
        when(listQuery.active()).thenReturn(listQuery);
        when(listQuery.orderByTaskCreateTime()).thenReturn(listQuery);
        when(listQuery.desc()).thenReturn(listQuery);
        Task task = mock(Task.class);
        when(task.getId()).thenReturn("task-1");
        when(task.getName()).thenReturn("Task");
        when(task.getAssignee()).thenReturn(ASSIGNEE);
        when(task.getCreateTime()).thenReturn(new Date(0));
        when(task.getProcessInstanceId()).thenReturn("pi-1");
        when(task.getFormKey()).thenReturn(null);
        when(listQuery.listPage(20, 20)).thenReturn(List.of(task));

        when(taskService.createTaskQuery()).thenReturn(countQuery, listQuery);

        PageResult<ActiveTaskSnapshot> page = adapter.findActiveAssignedTo(ASSIGNEE, PageQuery.of(1, 20));

        assertThat(page.content().getFirst().formKey()).isNull();
    }

    @Test
    void findActiveForGroups_andIsCandidate_ignoreTheAssignee_andAskNothingWithoutGroup() {
        TaskQuery query = mock(TaskQuery.class, org.mockito.Mockito.RETURNS_SELF);
        when(query.count()).thenReturn(1L);
        when(query.listPage(0, 20)).thenReturn(List.of());
        when(taskService.createTaskQuery()).thenReturn(query);

        assertThat(adapter.findActiveForGroups(java.util.Set.of("B", "A"), PageQuery.of(0, 20)).totalElements()).isEqualTo(1);
        assertThat(adapter.isCandidate("task-1", java.util.Set.of("A"))).isTrue();
        verify(query, org.mockito.Mockito.atLeastOnce()).taskCandidateGroupIn(List.of("A", "B"));
        verify(query).taskId("task-1");
        verify(query, org.mockito.Mockito.atLeast(2)).ignoreAssigneeValue();

        org.mockito.Mockito.clearInvocations(taskService);
        assertThat(adapter.findActiveForGroups(java.util.Set.of(), PageQuery.of(0, 20)).content()).isEmpty();
        assertThat(adapter.isCandidate("task-1", java.util.Set.of())).isFalse();
        assertThat(adapter.isCandidate(" ", java.util.Set.of("A"))).isFalse();
        org.mockito.Mockito.verifyNoInteractions(taskService);
    }

    private TaskQuery freshListQuery() {
        TaskQuery listQuery = mock(TaskQuery.class);
        when(listQuery.taskAssignee(ASSIGNEE)).thenReturn(listQuery);
        when(listQuery.active()).thenReturn(listQuery);
        when(listQuery.orderByTaskCreateTime()).thenReturn(listQuery);
        when(listQuery.desc()).thenReturn(listQuery);
        when(listQuery.listPage(20, 20)).thenReturn(List.of());
        return listQuery;
    }
}
