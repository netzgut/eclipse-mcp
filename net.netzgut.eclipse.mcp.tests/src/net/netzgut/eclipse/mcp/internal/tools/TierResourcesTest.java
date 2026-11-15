package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

@NullMarked
class TierResourcesTest {

    private static final ResourceCatalog.Resource ACTIVE   = new ResourceCatalog.Resource("eclipse://editor/active",   //
                                                                                          "active",
                                                                                          "test",
                                                                                          "text/plain");
    private static final ResourceCatalog.Template PROBLEMS =
        new ResourceCatalog.Template("eclipse://problems/{project}",                                                   //
                                     "problems",
                                     "test",
                                     "text/plain");

    private static final ResourceCatalog CATALOG = new ResourceCatalog() {

        @Override
        public List<Resource> resources() {
            return List.of(ACTIVE);
        }

        @Override
        public List<Template> templates() {
            return List.of(PROBLEMS);
        }

        @Override
        public @Nullable Contents read(String uri) {
            return new Contents(uri, "text/plain", "contents");
        }
    };

    @Nested
    class TierOn {

        private final ResourceCatalog resources = new TierResources(CATALOG, //
                                                                    Tier.READ,
                                                                    () -> EnumSet.of(Tier.READ));

        @Test
        void shouldListTheResources() {
            // ACT & ASSERT
            assertEquals(List.of(ACTIVE), this.resources.resources());
        }

        @Test
        void shouldListTheTemplates() {
            // ACT & ASSERT
            assertEquals(List.of(PROBLEMS), this.resources.templates());
        }

        @Test
        void shouldReadAResource() {
            // ACT & ASSERT
            assertEquals(new ResourceCatalog.Contents(ACTIVE.uri(), "text/plain", "contents"),
                         this.resources.read(ACTIVE.uri()));
        }
    }

    @Nested
    class TierOff {

        private final ResourceCatalog resources =
            new TierResources(CATALOG, Tier.READ, () -> Set.of(Tier.EDIT, Tier.BUILD));

        @Test
        void shouldListNoResources() {
            // ACT & ASSERT
            assertEquals(List.of(), this.resources.resources());
        }

        @Test
        void shouldListNoTemplates() {
            // ACT & ASSERT
            assertEquals(List.of(), this.resources.templates());
        }

        @Test
        void shouldReadNothing() {
            // ACT & ASSERT
            assertNull(this.resources.read(ACTIVE.uri()));
        }
    }
}
