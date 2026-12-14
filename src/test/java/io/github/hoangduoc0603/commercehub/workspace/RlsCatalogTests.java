package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

// N11 tầng 1 (ADR-0010): đọc catalog của PostgreSQL sau khi Flyway chạy xong, kiểm schema THẬT thay vì chữ trong file
// SQL. Test tự tìm bảng, nên bảng thêm ở migration sau cũng bị kiểm mà không phải sửa test.
// Catalog đọc được bằng workspace_app và không chịu RLS.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RlsCatalogTests {

    // Bảng không thuộc Workspace nào. Thêm tên vào đây là quyết định về bảo mật: phải ghi lý do.
    // - account: Account tồn tại độc lập với mọi Workspace (GLOSSARY).
    // - flyway_schema_history: lịch sử migration, không có dữ liệu của nhà bán.
    // - idempotency_key: key của POST /v1/workspaces thuộc Account, vì lúc gửi chưa có Workspace (G1-04, rest-api.md).
    // - member_outbox: relay gửi event của mọi Workspace trong một lần quét (case 5). Có RLS thì relay phải BYPASSRLS,
    //   tức mở cả bảng member. Không endpoint nào đọc bảng này; workspace_id nằm trong payload.
    private static final List<String> GLOBAL_TABLES =
            List.of("account", "flyway_schema_history", "idempotency_key", "member_outbox");

    // PostgreSQL không giữ nguyên văn câu CREATE POLICY: pg_get_expr dựng lại chữ từ cây biểu thức đã phân tích, nên có
    // thêm ngoặc và ép kiểu. Nâng major PostgreSQL mà cách dựng đổi thì sửa hằng số này sau khi so lại ý nghĩa.
    private static final String POLICY_EXPRESSION =
            "(workspace_id = (NULLIF(current_setting('app.workspace_id'::text, true), ''::text))::uuid)";

    // Phần chung của các truy vấn về bảng: các quan hệ chứa dữ liệu, kèm cờ scoped = có cột workspace_id.
    // relkind: r bảng thường, p bảng cha partition, m materialized view, f foreign table. Hai loại sau không bật được
    // RLS, nên nếu ai tạo chúng thì test phải đỏ chứ không được bỏ qua.
    // Quét mọi schema trừ schema hệ thống: bảng ở schema khác public cũng phải đạt.
    private static final String RELATIONS = """
            with relation as (
                select c.oid, c.relname, c.relowner, c.relrowsecurity, c.relforcerowsecurity,
                       exists (select 1 from pg_attribute a
                               where a.attrelid = c.oid and a.attname = 'workspace_id'
                                 and not a.attisdropped) as scoped
                from pg_class c
                join pg_namespace n on n.oid = c.relnamespace
                where c.relkind in ('r', 'p', 'm', 'f')
                  and n.nspname !~ '^pg_' and n.nspname <> 'information_schema'
            )
            """;

    @Autowired
    JdbcClient jdbc;

    @Test
    void N11_catalogTableWithoutWorkspaceIdMustBeAllowed() {
        // So đúng danh sách, không chỉ "nằm trong": tên cũ còn sót trong GLOBAL_TABLES cũng làm test đỏ.
        assertThat(strings("select relname from relation where not scoped"))
                .containsExactlyInAnyOrderElementsOf(GLOBAL_TABLES);
    }

    @Test
    void N11_catalogWorkspaceTablesEnableAndForceRls() {
        // Đối chứng: truy vấn tìm bảng hỏng thì danh sách vi phạm rỗng và test xanh giả.
        assertThat(workspaceTables()).contains("workspace", "member", "member_role");
        assertThat(strings("""
                select relname from relation
                where scoped and not (relrowsecurity and relforcerowsecurity)"""))
                .as("bảng có workspace_id mà thiếu ENABLE hoặc FORCE ROW LEVEL SECURITY")
                .isEmpty();
    }

    @Test
    void N11_catalogWorkspaceTablesHaveExactlyTheIsolationPolicy() {
        List<Policy> actual = jdbc.sql(RELATIONS + """
                select r.relname                                as table_name,
                       p.polcmd::text                           as command,
                       p.polpermissive                          as permissive,
                       p.polroles = '{0}'::oid[]                as every_role,
                       pg_get_expr(p.polqual, p.polrelid)       as using_expression,
                       pg_get_expr(p.polwithcheck, p.polrelid)  as check_expression
                from relation r
                join pg_policy p on p.polrelid = r.oid""").query(Policy.class).list();

        // Mỗi bảng đúng MỘT policy. Nhiều policy permissive được nối bằng OR, nên chỉ một policy thừa USING (true) là
        // mất cô lập. So cả danh sách nên thiếu, thừa hay sai mẫu đều đỏ, và thông báo lỗi in ra policy sai.
        List<Policy> expected = workspaceTables().stream()
                .map(table -> new Policy(table, "*", true, true, POLICY_EXPRESSION, POLICY_EXPRESSION))
                .toList();
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void N11_catalogForeignKeysToWorkspaceTablesPairWorkspaceId() {
        // conkey và confkey là hai mảng số thứ tự cột, ghép theo vị trí. unnest hai mảng cùng lúc cho từng cặp
        // (cột con, cột cha). FK trỏ tới bảng có workspace_id phải có một cặp mà CẢ HAI cột đều tên workspace_id.
        // Chỉ kiểm "có cột workspace_id" là chưa đủ: FK ghép sai vị trí vẫn lọt.
        assertThat(strings("""
                select fk.conrelid::regclass || '.' || fk.conname
                from pg_constraint fk
                join relation parent on parent.oid = fk.confrelid and parent.scoped
                where fk.contype = 'f'
                  and not exists (
                      select 1
                      from unnest(fk.conkey, fk.confkey) as pair (child_column, parent_column)
                      join pg_attribute child_attribute
                        on child_attribute.attrelid = fk.conrelid and child_attribute.attnum = pair.child_column
                      join pg_attribute parent_attribute
                        on parent_attribute.attrelid = fk.confrelid and parent_attribute.attnum = pair.parent_column
                      where child_attribute.attname = 'workspace_id'
                        and parent_attribute.attname = 'workspace_id')"""))
                .as("FK trỏ tới bảng có workspace_id mà không ghép cột này")
                .isEmpty();
    }

    @Test
    void N11_catalogRuntimeRoleDoesNotOwnTables() {
        // pg_has_role(..., 'MEMBER') đúng khi workspace_app LÀ chủ bảng hoặc là thành viên (cả gián tiếp) của chủ bảng.
        // Cả hai đều có thể dẫn tới quyền tắt RLS; chỉ so tên chủ bảng sẽ bỏ sót trường hợp sau.
        assertThat(strings("""
                select relname || ' thuộc ' || pg_get_userbyid(relowner) from relation
                where pg_has_role('workspace_app', relowner, 'MEMBER')"""))
                .as("bảng mà workspace_app có quyền của chủ bảng")
                .isEmpty();
    }

    @Test
    void N11_catalogLoginRolesCannotBypassRls() {
        // Superuser và BYPASSRLS bỏ qua mọi policy, kể cả FORCE. workspace_lookup có BYPASSRLS nhưng NOLOGIN.
        // Chỉ xét role của service: superuser "test" là của Testcontainers, lab không có.
        // Trong LIKE, "_" khớp một ký tự bất kỳ. SQL cần "\_" để khớp đúng dấu gạch dưới; chuỗi Java viết là "\\_".
        assertThat(jdbc.sql("""
                select rolname from pg_roles
                where rolname like 'workspace\\_%' and rolcanlogin
                  and (rolsuper or rolbypassrls)""").query(String.class).list())
                .as("role đăng nhập được mà bỏ qua RLS")
                .isEmpty();
        // BYPASSRLS không được thừa kế, nhưng thành viên có quyền SET có thể SET ROLE sang role đó. Trong các role đăng
        // nhập của service, chỉ workspace_migrator được phép (ADR-0010: Job Flyway tạo hàm _lookup).
        assertThat(jdbc.sql("""
                select pg_has_role('workspace_app', 'workspace_lookup', 'MEMBER')""").query(Boolean.class).single())
                .as("workspace_app là thành viên của workspace_lookup")
                .isFalse();
    }

    @Test
    void N11_catalogSecurityDefinerFunctionsAreExactlyTheAllowedLookups() {
        // prosecdef: hàm SECURITY DEFINER. Quét mọi schema trừ schema hệ thống, bất kể hàm thuộc role nào.
        // regprocedure in tên kèm kiểu tham số. proconfig là các mệnh đề SET của hàm; hàm không có SET nào thì là NULL.
        // 'public' ở đây là giả role PUBLIC, không phải schema public.
        List<LookupFunction> actual = jdbc.sql("""
                select p.oid::regprocedure::text                                 as signature,
                       pg_get_function_result(p.oid)                             as result,
                       pg_get_userbyid(p.proowner)                               as owner,
                       array_to_string(p.proconfig, '; ')                        as settings,
                       has_function_privilege('public', p.oid, 'EXECUTE')        as public_can_execute,
                       has_function_privilege('workspace_app', p.oid, 'EXECUTE') as app_can_execute
                from pg_proc p
                join pg_namespace n on n.oid = p.pronamespace
                where p.prosecdef
                  and n.nspname !~ '^pg_' and n.nspname <> 'information_schema'""").query(LookupFunction.class).list();

        // Mỗi hàm là một đường đọc xuyên qua RLS. Thêm dòng vào đây là quyết định về bảo mật: hàm chỉ được trả ID hoặc
        // số đếm (ADR-0010). Test kiểm kiểu trả về, còn nội dung trả về phải xem khi review.
        assertThat(actual).containsExactlyInAnyOrder(
                lookup("lookup_workspace_ids(uuid)", "SETOF uuid"),
                lookup("lookup_owned_workspace_count(uuid)", "bigint"));
    }

    @Test
    void N11_catalogLookupRoleHasOnlyTheColumnsItNeeds() {
        // BYPASSRLS bỏ qua policy, không bỏ qua GRANT. Quyền cấp theo cột là lớp chặn cuối: thân hàm viết sai cũng
        // không đọc được tên Workspace hay email.
        assertThat(strings("""
                select relation.relname || '.' || a.attname
                from relation
                join pg_attribute a on a.attrelid = relation.oid and a.attnum > 0 and not a.attisdropped
                where has_column_privilege('workspace_lookup', relation.oid, a.attnum, 'SELECT')"""))
                .containsExactlyInAnyOrder("member.id", "member.workspace_id", "member.account_id",
                        "member_role.workspace_id", "member_role.member_id", "member_role.role");

        // has_any_column_privilege tính cả quyền trên cả bảng lẫn quyền theo cột. DELETE và TRUNCATE chỉ cấp được theo
        // bảng nên phải hỏi riêng. Nhiều quyền cách nhau bằng dấu phẩy: có MỘT trong số đó là true.
        assertThat(strings("""
                select relname from relation
                where has_any_column_privilege('workspace_lookup', oid, 'INSERT, UPDATE')
                   or has_table_privilege('workspace_lookup', oid, 'DELETE, TRUNCATE')"""))
                .as("bảng mà workspace_lookup ghi được")
                .isEmpty();

        // Quyền CREATE chỉ có trong lúc migration tạo hàm.
        assertThat(jdbc.sql("select has_schema_privilege('workspace_lookup', 'public', 'CREATE')")
                .query(Boolean.class).single())
                .as("workspace_lookup tạo được object trong schema public")
                .isFalse();
    }

    private static LookupFunction lookup(String signature, String result) {
        return new LookupFunction(signature, result, "workspace_lookup", "search_path=public, pg_temp", false, true);
    }

    private List<String> workspaceTables() {
        return strings("select relname from relation where scoped");
    }

    private List<String> strings(String query) {
        return jdbc.sql(RELATIONS + query).query(String.class).list();
    }

    // Một dòng của pg_policy. JdbcClient ghép cột snake_case vào tên thành phần của record (table_name → tableName).
    // command '*' là FOR ALL; everyRole là không có mệnh đề TO (polroles = {0}, tức PUBLIC).
    record Policy(String tableName, String command, boolean permissive, boolean everyRole,
                  String usingExpression, String checkExpression) {
    }

    // Một hàm SECURITY DEFINER trong pg_proc, kèm ai gọi được hàm đó.
    record LookupFunction(String signature, String result, String owner, String settings,
                          boolean publicCanExecute, boolean appCanExecute) {
    }
}
