package io.github.hoangduoc0603.commercehub.workspace.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

// Scope (F1.2b): "mọi Shop/Warehouse" hoặc một danh sách ID. Bất biến giống CHECK trong DB (member_shop_scope_check).
class ScopeTests {

    @Test
    void F1_2b_allScopeCannotListIds() {
        assertThatThrownBy(() -> new Scope(true, List.of(UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void F1_2b_duplicateIdsAreRemovedKeepingOrder() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        assertThat(new Scope(false, List.of(b, a, b)).ids()).containsExactly(b, a);
    }

    @Test
    void F1_2b_idsCannotBeChangedFromOutside() {
        List<UUID> source = new ArrayList<>(List.of(UUID.randomUUID()));
        Scope scope = new Scope(false, source);

        source.add(UUID.randomUUID());

        assertThat(scope.ids()).hasSize(1);
        assertThatThrownBy(() -> scope.ids().add(UUID.randomUUID())).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void F1_2b_allIsEveryShopWithEmptyIds() {
        assertThat(Scope.ALL.all()).isTrue();
        assertThat(Scope.ALL.ids()).isEmpty();
    }
}
