package io.openaev.utils.fixtures.composers;

import static io.openaev.utils.fixtures.FindingFixture.defaultFieldOf;
import static io.openaev.utils.fixtures.FindingOccurrenceFixture.createOccurrence;

import io.openaev.database.model.Finding;
import io.openaev.database.model.Tag;
import io.openaev.database.repository.FindingRepository;
import io.openaev.utils.fixtures.FindingLocationFixture;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class FindingComposer extends ComposerBase<Finding> {

  @Autowired private FindingRepository findingRepository;
  @Autowired private FindingOccurrenceComposer findingOccurrenceComposer;
  @Autowired private FindingLocationComposer findingLocationComposer;

  public class Composer extends InnerComposerBase<Finding> {

    private final Finding finding;
    private Optional<InjectComposer.Composer> injectComposer = Optional.empty();
    private Optional<FindingOccurrenceComposer.Composer> occurrenceComposer = Optional.empty();
    private Optional<FindingLocationComposer.Composer> locationComposer = Optional.empty();
    private final List<TagComposer.Composer> tagComposers = new ArrayList<>();
    private final String field;

    public Composer(Finding finding) {
      this.finding = finding;
      this.field = defaultFieldOf(finding.getType());
    }

    /** The contract output field of the occurrences recorded by {@link #withInject}. */
    public String field() {
      return field;
    }

    /** Links the finding to the inject and records its occurrence there, like the write paths. */
    public Composer withInject(InjectComposer.Composer injectComposer) {
      this.injectComposer = Optional.of(injectComposer);
      this.occurrenceComposer =
          Optional.of(
              findingOccurrenceComposer.forOccurrence(
                  createOccurrence(finding, injectComposer.get(), Instant.now(), field)));
      return this;
    }

    /** Locates the finding on the endpoint. */
    public Composer withEndpoint(EndpointComposer.Composer endpointComposer) {
      return withLocation(
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withEndpoint(endpointComposer));
    }

    /** Locates the finding on the user. */
    public Composer withUser(UserComposer.Composer userComposer) {
      return withLocation(
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withUser(userComposer));
    }

    public Composer withTag(TagComposer.Composer tagComposer) {
      tagComposers.add(tagComposer);
      Set<Tag> tempTags = this.finding.getTags();
      tempTags.add(tagComposer.get());
      this.finding.setTags(tempTags);
      return this;
    }

    public Composer withLocation(FindingLocationComposer.Composer locationComposer) {
      this.locationComposer = Optional.of(locationComposer);
      this.finding.setLocation(locationComposer.get());
      return this;
    }

    @Override
    public FindingComposer.Composer persist() {
      injectComposer.ifPresent(InjectComposer.Composer::persist);
      // The finding belongs to the tenant of the inject that produced it
      injectComposer.ifPresent(inject -> this.finding.setTenant(inject.get().getTenant()));
      tagComposers.forEach(TagComposer.Composer::persist);
      // The location may be an existing one, shared with another finding
      locationComposer.ifPresent(location -> this.finding.setLocation(location.persist().get()));
      findingRepository.save(this.finding);
      occurrenceComposer.ifPresent(FindingOccurrenceComposer.Composer::persist);
      return this;
    }

    @Override
    public FindingComposer.Composer delete() {
      injectComposer.ifPresent(InjectComposer.Composer::delete);
      tagComposers.forEach(TagComposer.Composer::delete);
      occurrenceComposer.ifPresent(FindingOccurrenceComposer.Composer::delete);
      locationComposer.ifPresent(FindingLocationComposer.Composer::delete);
      findingRepository.delete(this.finding);
      return this;
    }

    @Override
    public Finding get() {
      return this.finding;
    }
  }

  public FindingComposer.Composer forFinding(Finding finding) {
    generatedItems.add(finding);
    return new FindingComposer.Composer(finding);
  }
}
