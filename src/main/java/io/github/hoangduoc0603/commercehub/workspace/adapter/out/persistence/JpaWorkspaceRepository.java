package io.github.hoangduoc0603.commercehub.workspace.adapter.out.persistence;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.WorkspaceRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Workspace;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JpaWorkspaceRepository implements WorkspaceRepository {

    private final EntityManager entityManager;
    private final JdbcClient jdbc;

    JpaWorkspaceRepository(EntityManager entityManager, JdbcClient jdbc) {
        this.entityManager = entityManager;
        this.jdbc = jdbc;
    }

    @Override
    public void add(Workspace workspace, Member owner) {
        // Workspace trước, vì member có FK tới workspace.
        entityManager.persist(workspace);
        // Lưu luôn các Role vào member_role.
        entityManager.persist(owner);
    }

    @Override
    public List<UUID> findWorkspaceIdsByAccountId(UUID accountId) {
        // Hàm trả về nhiều dòng nên được gọi trong FROM như một bảng.
        return jdbc.sql("""
                select found.workspace_id
                from lookup_workspace_ids(?) as found (workspace_id)
                order by found.workspace_id""")
                .param(accountId)
                .query(UUID.class)
                .list();
    }

    @Override
    public long countOwnedByAccountId(UUID accountId) {
        // Không đếm thẳng bảng member: RLS chỉ cho thấy Workspace hiện tại.
        return jdbc.sql("select lookup_owned_workspace_count(?)")
                .param(accountId)
                .query(Long.class)
                .single();
    }

    @Override
    public Optional<Workspace> findById(UUID workspaceId) {
        // find trả null khi không có dòng, hoặc khi RLS không cho thấy dòng đó.
        return Optional.ofNullable(entityManager.find(Workspace.class, workspaceId));
    }

    @Override
    public Optional<Member> findMember(UUID workspaceId, UUID accountId) {
        // RLS đã lọc, nhưng vẫn ghi rõ workspace_id (ADR-0010).
        return entityManager.createQuery("""
                        select m from Member m
                        where m.workspaceId = :workspaceId and m.accountId = :accountId""", Member.class)
                .setParameter("workspaceId", workspaceId)
                .setParameter("accountId", accountId)
                .getResultStream()
                .findFirst();
    }

    @Override
    public void addMember(Member member) {
        entityManager.persist(member);
    }

    @Override
    public List<Member> findMembers(UUID workspaceId) {
        // join fetch: Role nạp cùng câu SQL. Không có thì mỗi Member thêm một SELECT member_role khi đọc Role (N+1).
        // Hibernate 6+ tự bỏ dòng Member lặp do join, không cần distinct.
        return entityManager.createQuery("""
                        select m from Member m left join fetch m.roles
                        where m.workspaceId = :workspaceId
                        order by m.id""", Member.class)
                .setParameter("workspaceId", workspaceId)
                .getResultList();
    }

    @Override
    public void flush() {
        // UPDATE member ... WHERE id = ? AND version = ?, kèm DELETE/INSERT member_role cho Role đổi.
        entityManager.flush();
    }
}
