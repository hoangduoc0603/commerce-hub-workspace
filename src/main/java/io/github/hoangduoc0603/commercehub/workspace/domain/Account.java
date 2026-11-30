package io.github.hoangduoc0603.commercehub.workspace.domain;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

// Danh tính đăng nhập của một người (GLOSSARY), bảng account toàn cục (F1.1a). Annotation jakarta.persistence nằm
// trong domain theo quy ước ADR-0012, để khỏi nhân đôi class; Spring và adapter vẫn không được import ở đây.
// Không final, không record: Hibernate cần tạo object bằng constructor không tham số rồi gán field, và có thể sinh
// lớp con làm proxy.
@Entity
// Ghi rõ tên bảng dù trùng quy ước: đổi tên class sau này không âm thầm đổi tên bảng (validate sẽ báo, nhưng rõ vẫn hơn).
@Table(name = "account")
public class Account {

    // Khóa đại diện, UUIDv7 do service sinh (ADR-0009) và gán TRƯỚC khi lưu: không @GeneratedValue.
    // Không ghi bằng save(): entity có id bị coi là "không mới" nên save() chạy merge. Đường ghi duy nhất là
    // AccountRepository.insertIfAbsent (native query).
    @Id
    private UUID id;

    // Claim sub của JWT. updatable = false: Hibernate không bao giờ đưa cột này vào UPDATE; danh tính không đổi.
    @Column(nullable = false, updatable = false)
    private String subject;

    // Email đã chuẩn hóa (BR-01, bước 5). nullable = false chỉ là metadata cho validate/tài liệu; NOT NULL thật nằm
    // trong migration.
    @Column(nullable = false)
    private String email;

    // DEFAULT now() trong DB; INSERT native không gửi cột này. insertable/updatable = false: Hibernate cũng không bao giờ
    // ghi. Không cần @Generated của Hibernate: object trả ra luôn đọc từ DB bằng SELECT sau INSERT; riêng object vừa
    // new (chưa đọc lại) có createdAt là null. Field createdAt ứng với cột created_at nhờ naming strategy snake_case của
    // Boot.
    @Column(nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    // Cho Hibernate tạo object khi đọc từ DB. protected: code của mình không gọi được.
    protected Account() {
    }

    public Account(UUID id, String subject, String email) {
        this.id = id;
        this.subject = subject;
        // BR-01: chuẩn hóa ngay khi tạo, nên không tồn tại Account nào mang email chưa chuẩn hóa. Hibernate đọc từ DB
        // qua constructor không tham số và gán thẳng field, nên giá trị đã lưu không bị chuẩn hóa lại.
        this.email = normalizeEmail(email);
    }

    // BR-01: email so sánh không phân biệt hoa thường và bỏ khoảng trắng hai đầu.
    // strip(): bỏ ký tự mà Character.isWhitespace coi là khoảng trắng, gồm cả khoảng trắng Unicode như U+3000; trim()
    // chỉ bỏ ký tự <= U+0020. strip() KHÔNG bỏ khoảng trắng không ngắt dòng (U+00A0, U+2007, U+202F). Chấp nhận: Keycloak
    // giữ tính duy nhất của email (quyết định G1-02) và G1 không so sánh cột này.
    // Locale.ROOT: kết quả không phụ thuộc locale của JVM (locale tr đổi "I" thành "ı" không chấm).
    // Một nơi duy nhất chuẩn hóa: migration cố ý không có CHECK (lower() của PostgreSQL theo collation có thể lệch).
    private static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    public UUID getId() {
        return id;
    }

    public String getSubject() {
        return subject;
    }

    public String getEmail() {
        return email;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
