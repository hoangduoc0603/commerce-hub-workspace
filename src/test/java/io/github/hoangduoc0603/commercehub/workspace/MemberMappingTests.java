package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService;
import io.github.hoangduoc0603.commercehub.workspace.domain.Member;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// G1-05 bước 2: entity Member có version cho ETag (F1.2a) và đọc được Scope dạng danh sách ID (F1.2b).
// Đọc thuộc tính bằng JPQL theo TÊN field (shopScopeIds, warehouseScopeIds, version), không gọi getter: test biên dịch
// được trước khi entity có các field đó, và đỏ ở runtime khi thiếu. Đổi tên field thì sửa chuỗi JPQL ở đây.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class MemberMappingTests {

    @Autowired
    EntityManagerFactory emf;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WorkspaceService workspaces;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @Test
    void F1_2a_memberHasVersionAttributeForOptimisticLocking() {
        // @Version, không phải một field thường: Hibernate tự tăng và ghi UPDATE ... WHERE version = ? (rest-api.md).
        assertThat(emf.getMetamodel().entity(Member.class).hasVersionAttribute()).isTrue();
    }

    @Test
    void F1_2a_newOwnerStartsAtVersionZero() {
        String subject = UUID.randomUUID().toString();
        UUID workspaceId = workspaces.create(subject, subject + "@example.com", "Shop Lan", null).id();

        Long version = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                (Long) entityManager.createQuery("select m.version from Member m where m.workspaceId = :w")
                        .setParameter("w", workspaceId)
                        .getSingleResult()));

        assertThat(version).isZero();
    }

    @Test
    void F1_2b_scopeIdsAreReadBackInStoredOrder() {
        String subject = UUID.randomUUID().toString();
        UUID workspaceId = workspaces.create(subject, subject + "@example.com", "Shop Lan", null).id();
        UUID shopA = UUID.randomUUID();
        UUID shopB = UUID.randomUUID();
        UUID warehouse = UUID.randomUUID();
        UUID memberId = addOperator(workspaceId, List.of(shopA, shopB), List.of(warehouse));

        Object[] scope = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                (Object[]) entityManager.createQuery("""
                                select m.shopScopeAll, m.shopScopeIds, m.warehouseScopeAll, m.warehouseScopeIds
                                from Member m where m.id = :id""")
                        .setParameter("id", memberId)
                        .getSingleResult()));

        assertThat(scope[0]).isEqualTo(false);
        assertThat(uuids(scope[1])).containsExactly(shopA, shopB);
        assertThat(scope[2]).isEqualTo(false);
        assertThat(uuids(scope[3])).containsExactly(warehouse);
    }

    @Test
    void F1_2b_scopeAllReadsBackAsEmptyIds() {
        String subject = UUID.randomUUID().toString();
        UUID workspaceId = workspaces.create(subject, subject + "@example.com", "Shop Lan", null).id();

        // Owner do POST /v1/workspaces tạo: Scope {all}, DB tự điền '{}' cho hai cột ID.
        Object ids = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                entityManager.createQuery("select m.shopScopeIds from Member m where m.workspaceId = :w")
                        .setParameter("w", workspaceId)
                        .getSingleResult()));

        assertThat(uuids(ids)).isEmpty();
    }

    // Chèn thẳng bằng SQL: bước 2 chỉ kiểm ánh xạ đọc. Đường ghi qua application (addMember) có ở bước 3.
    private UUID addOperator(UUID workspaceId, List<UUID> shopIds, List<UUID> warehouseIds) {
        UUID accountId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        CurrentWorkspace.callOutside(() -> transaction.execute(status ->
                jdbc.sql("insert into account (id, subject, email) values (?, ?, 'minh@example.com')")
                        .param(accountId).param(accountId.toString()).update()));
        CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            jdbc.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, shop_scope_ids,
                                        warehouse_scope_all, warehouse_scope_ids)
                    values (?, ?, ?, false, ?::uuid[], false, ?::uuid[])""")
                    .param(memberId).param(workspaceId).param(accountId)
                    .param(arrayLiteral(shopIds)).param(arrayLiteral(warehouseIds))
                    .update();
            jdbc.sql("insert into member_role (workspace_id, member_id, role) values (?, ?, 'OPERATOR')")
                    .param(workspaceId).param(memberId).update();
            return null;
        }));
        return memberId;
    }

    private static String arrayLiteral(List<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }

    // Field có thể là UUID[] hoặc List<UUID>/Set<UUID> tùy cách ánh xạ: test chỉ quan tâm các ID và thứ tự.
    private static List<UUID> uuids(Object value) {
        if (value instanceof UUID[] array) {
            return Arrays.asList(array);
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(UUID.class::cast).toList();
        }
        throw new AssertionError("Unexpected type for scope ids: " + (value == null ? "null" : value.getClass()));
    }
}
