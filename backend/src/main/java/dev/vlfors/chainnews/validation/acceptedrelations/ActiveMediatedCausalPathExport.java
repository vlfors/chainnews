package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;
import java.util.List;

/** Stable, bounded cursor export of ACTIVE current mediated paths in path ID order for graph rebuild. */
public interface ActiveMediatedCausalPathExport {
    int MAX_PAGE_SIZE = 500;
    ActiveMediatedCausalPathExport EMPTY = new ActiveMediatedCausalPathExport() {
        @Override
        public ActiveMediatedCausalPathExportHandle open() {
            var now = Instant.EPOCH;
            return new ActiveMediatedCausalPathExportHandle("empty-paths", "empty", now, Instant.MAX);
        }

        @Override
        public ActiveMediatedCausalPathPage read(String exportId, String cursor, int pageSize) {
            return new ActiveMediatedCausalPathPage(
                    exportId,
                    "empty",
                    List.of(),
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                    null);
        }

        @Override
        public void close(String exportId) {}
    };

    ActiveMediatedCausalPathExportHandle open();

    ActiveMediatedCausalPathPage read(String exportId, String cursor, int pageSize);

    void close(String exportId);
}
