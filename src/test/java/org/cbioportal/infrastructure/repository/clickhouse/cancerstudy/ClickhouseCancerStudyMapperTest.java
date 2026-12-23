package org.cbioportal.infrastructure.repository.clickhouse.cancerstudy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.cbioportal.domain.cancerstudy.CancerStudyMetadata;
import org.cbioportal.domain.cancerstudy.ResourceCount;
import org.cbioportal.infrastructure.repository.clickhouse.AbstractTestcontainers;
import org.cbioportal.infrastructure.repository.clickhouse.config.MyBatisConfig;
import org.cbioportal.legacy.web.parameter.sort.StudySortBy;
import org.cbioportal.shared.SortAndSearchCriteria;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringRunner;

/**
 * Covers {@code getCancerStudiesMetadataId}, which has to return the same studies as {@code
 * getCancerStudiesMetadataSummary}, and {@code getResourceCountsForAllStudies}, which had no
 * coverage at all and was still reading the legacy resource_sample/resource_patient tables after
 * the importer stopped writing them. The test schema's stale copies of those tables were what kept
 * it passing; once the test schema matched production, the query could not resolve its tables.
 */
@RunWith(SpringRunner.class)
@Import(MyBatisConfig.class)
@JdbcTest
@DirtiesContext
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(initializers = AbstractTestcontainers.Initializer.class)
public class ClickhouseCancerStudyMapperTest {

  @Autowired private ClickhouseCancerStudyMapper mapper;

  @Test
  public void getResourceCountsForAllStudies_readsUnifiedResourceDataTable() {
    List<ResourceCount> counts = mapper.getResourceCountsForAllStudies();

    assertThat(counts).isNotEmpty();
    // Sample- and patient-level resources both contribute; study-level ones belong to neither
    // half and must not appear.
    assertThat(counts).noneMatch(c -> "FIGURES".equals(c.resourceId()));
  }

  @Test
  public void getResourceCountsForAllStudies_scopesJoinsByStudy() {
    // resource stores stable ids, which repeat across studies -- the seed deliberately gives
    // acc_tcga a sample carrying study_tcga_pub's barcode. Joins that are not scoped by
    // cancer_study_id inflate these counts.
    List<ResourceCount> heSlide =
        mapper.getResourceCountsForAllStudies().stream()
            .filter(c -> "HE_SLIDE".equals(c.resourceId()))
            .toList();

    assertThat(heSlide).isNotEmpty();
    for (ResourceCount count : heSlide) {
      assertThat(count.sampleCount())
          .as("sampleCount for HE_SLIDE in %s", count.cancerStudyIdentifier())
          .isLessThanOrEqualTo(2);
    }
  }

  @Test
  public void getCancerStudiesMetadataId_returnsOnlyIdsOfSummaryStudies() {
    List<CancerStudyMetadata> studies = mapper.getCancerStudiesMetadataId(criteria("", "", ""));

    // study_genie_pub has no sample lists and wsi_test_study has no reference genome either, so
    // the summary leaves both out.
    assertThat(studies)
        .containsExactlyInAnyOrder(
            new CancerStudyMetadata(1, "study_tcga_pub"), new CancerStudyMetadata(2, "acc_tcga"));
    assertThat(identifiers(studies))
        .containsExactlyInAnyOrderElementsOf(
            identifiers(mapper.getCancerStudiesMetadataSummary(criteria("", "", ""), List.of())));
  }

  @Test
  public void getCancerStudiesMetadataId_sortsLikeSummary() {
    for (StudySortBy sortBy : StudySortBy.values()) {
      for (String direction : List.of("ASC", "DESC")) {
        // The study id breaks ties, so the order is the same on every run.
        SortAndSearchCriteria criteria =
            criteria("", sortBy.getOriginalValue(), direction + ", cancerStudyIdentifier");

        assertThat(identifiers(mapper.getCancerStudiesMetadataId(criteria)))
            .as("sortBy=%s %s", sortBy, direction)
            .hasSize(2)
            .isEqualTo(identifiers(mapper.getCancerStudiesMetadataSummary(criteria, List.of())));
      }
    }
  }

  @Test
  public void getCancerStudiesMetadataId_searchesLikeSummary() {
    // In order: a study id, a cancer type name in upper case, a cancer type id, two terms that
    // match different fields, a term that matches both studies, and no match.
    for (String keyword :
        List.of("acc_tcga", "ADRENOCORTICAL", "brca", "nature breast", "tcga", "no_such_study")) {
      SortAndSearchCriteria criteria = criteria(keyword, "", "");

      assertThat(identifiers(mapper.getCancerStudiesMetadataId(criteria)))
          .as("keyword=%s", keyword)
          .isEqualTo(identifiers(mapper.getCancerStudiesMetadataSummary(criteria, List.of())));
    }
    assertThat(identifiers(mapper.getCancerStudiesMetadataId(criteria("brca", "", ""))))
        .containsExactly("study_tcga_pub");
    assertThat(identifiers(mapper.getCancerStudiesMetadataId(criteria("tcga", "", ""))))
        .containsExactly("acc_tcga", "study_tcga_pub");
  }

  private static SortAndSearchCriteria criteria(String keyword, String sortField, String order) {
    return new SortAndSearchCriteria(keyword, sortField, order, null, null);
  }

  private static List<String> identifiers(List<CancerStudyMetadata> studies) {
    return studies.stream().map(CancerStudyMetadata::cancerStudyIdentifier).toList();
  }
}
