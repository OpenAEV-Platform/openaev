package io.openaev.utils.fixtures.composers;

import static io.openaev.utils.fixtures.FindingOccurrenceFixture.createOccurrence;

import io.openaev.database.model.*;
import io.openaev.database.repository.InjectDocumentRepository;
import io.openaev.database.repository.InjectRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class InjectComposer extends ComposerBase<Inject> {
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectDocumentRepository injectDocumentRepository;
  @Autowired private FindingOccurrenceComposer findingOccurrenceComposer;

  public class Composer extends TenantInnerComposerBase<Inject> {
    private final Inject inject;
    private Optional<InjectorContractComposer.Composer> injectorContractComposer = Optional.empty();
    private final List<TagComposer.Composer> tagComposers = new ArrayList<>();
    private final List<EndpointComposer.Composer> endpointComposers = new ArrayList<>();
    private Optional<InjectStatusComposer.Composer> injectStatusComposers = Optional.empty();
    private Optional<InjectTestStatusComposer.Composer> injectTestStatusComposers =
        Optional.empty();
    private final List<DocumentComposer.Composer> documentComposers = new ArrayList<>();
    private final List<TeamComposer.Composer> teamComposers = new ArrayList<>();
    private final List<ExerciseComposer.Composer> exerciseComposers = new ArrayList<>();
    private final List<AssetGroupComposer.Composer> assetGroupComposers = new ArrayList<>();
    private final List<InjectExpectationComposer.Composer> expectationComposers = new ArrayList<>();
    private final List<FindingComposer.Composer> findingComposers = new ArrayList<>();
    private final List<FindingOccurrenceComposer.Composer> findingOccurrenceComposers =
        new ArrayList<>();

    public Composer(Inject inject) {
      this.inject = inject;
    }

    public Composer withTenant(Tenant tenant) {
      chooseTenant(tenant);
      return this;
    }

    public Composer withTag(TagComposer.Composer tagComposer) {
      tagComposers.add(tagComposer);
      Set<Tag> tempTags = this.inject.getTags();
      tempTags.add(tagComposer.get());
      this.inject.setTags(tempTags);
      return this;
    }

    public Composer withInjectorContract(
        InjectorContractComposer.Composer injectorContractComposer) {
      this.injectorContractComposer = Optional.of(injectorContractComposer);
      this.inject.setInjectorContract(injectorContractComposer.get());
      return this;
    }

    public Composer withDocument(DocumentComposer.Composer documentComposer) {
      this.documentComposers.add(documentComposer);
      List<InjectDocument> tempDocs = this.inject.getDocuments();
      InjectDocument newDoc = new InjectDocument();
      newDoc.setDocument(documentComposer.get());
      newDoc.setInject(this.inject);
      tempDocs.add(newDoc);
      this.inject.setDocuments(tempDocs);
      return this;
    }

    public Composer withTeam(TeamComposer.Composer teamComposer) {
      this.teamComposers.add(teamComposer);
      List<Team> tempTeams = this.inject.getTeams();
      tempTeams.add(teamComposer.get());
      this.inject.setTeams(tempTeams);
      return this;
    }

    public Composer withExercise(ExerciseComposer.Composer exerciseComposer) {
      this.exerciseComposers.add(exerciseComposer);
      this.inject.setExercise(exerciseComposer.get());
      return this;
    }

    public Composer withId(String id) {
      this.inject.setId(id);
      return this;
    }

    public Composer withInjectStatus(InjectStatusComposer.Composer injectStatus) {
      injectStatusComposers = Optional.of(injectStatus);
      injectStatus.get().setInject(this.inject);
      this.inject.setStatus(injectStatus.get());
      return this;
    }

    public Composer withInjectTestStatus(InjectTestStatusComposer.Composer injectTestStatus) {
      injectTestStatusComposers = Optional.of(injectTestStatus);
      injectTestStatus.get().setInject(this.inject);
      return this;
    }

    public Composer withEndpoint(EndpointComposer.Composer endpointComposer) {
      endpointComposers.add(endpointComposer);
      List<Asset> assets = inject.getAssets();
      assets.add(endpointComposer.get());
      this.inject.setAssets(assets);
      return this;
    }

    public Composer withAssetGroup(AssetGroupComposer.Composer assetGroupComposer) {
      assetGroupComposers.add(assetGroupComposer);
      List<AssetGroup> tempAssetGroups = this.inject.getAssetGroups();
      tempAssetGroups.add(assetGroupComposer.get());
      this.inject.setAssetGroups(tempAssetGroups);
      return this;
    }

    public Composer withExpectation(InjectExpectationComposer.Composer expectationComposer) {
      expectationComposers.add(expectationComposer);
      List<BaseInjectExpectation> tempExpectations = this.inject.getExpectations();
      tempExpectations.add(expectationComposer.get());
      expectationComposer.get().setInject(this.inject);
      this.inject.setExpectations(tempExpectations);
      return this;
    }

    public Composer withDependsOn(Inject injectParent) {
      InjectDependency injectDependency = new InjectDependency();
      InjectDependencyId injectDependencyId = new InjectDependencyId();
      injectDependencyId.setInjectParent(injectParent);
      injectDependencyId.setInjectChildren(this.inject);
      injectDependency.setCompositeId(injectDependencyId);
      this.inject.setDependsOn(new ArrayList<>(List.of(injectDependency)));
      return this;
    }

    public Composer withFinding(FindingComposer.Composer findingComposer) {
      findingComposers.add(findingComposer);
      Finding finding = findingComposer.get();
      finding.setInject(this.inject);
      findingOccurrenceComposers.add(
          findingOccurrenceComposer.forOccurrence(
              createOccurrence(finding, this.inject, Instant.now(), finding.getField())));
      return this;
    }

    @Override
    public Composer persist() {
      // An inject carries the tenant of its simulation, whether the test attached it with an
      // exercise composer or set it on the entity, or of its scenario when the parent composer gave
      // it one. A tenant chosen with withTenant, or set on the entity, is the one of the inject.
      Optional.ofNullable(inject.getExercise())
          .map(Exercise::getTenant)
          .ifPresent(this::inheritTenant);
      Tenant tenant = resolveTenant();
      // The contract, the endpoints and the teams take the tenant of the inject unless the test
      // chose another one for them.
      injectorContractComposer.ifPresent(composer -> composer.inheritTenant(tenant));
      endpointComposers.forEach(composer -> composer.inheritTenant(tenant));
      teamComposers.forEach(composer -> composer.inheritTenant(tenant));
      this.injectorContractComposer.ifPresent(
          composer -> {
            composer.persist();
            if (this.inject.getContent() == null) {
              this.inject.setContent(composer.getInjectContent());
            }
          });
      assetGroupComposers.forEach(AssetGroupComposer.Composer::persist);
      endpointComposers.forEach(EndpointComposer.Composer::persist);
      tagComposers.forEach(TagComposer.Composer::persist);
      teamComposers.forEach(TeamComposer.Composer::persist);
      exerciseComposers.forEach(ExerciseComposer.Composer::persist);
      documentComposers.forEach(DocumentComposer.Composer::persist);
      // A finding belongs to the tenant of the inject that produced it, and the inject save
      // cascades to it
      findingComposers.forEach(composer -> composer.get().setTenant(tenant));
      injectRepository.save(inject);
      injectStatusComposers.ifPresent(InjectStatusComposer.Composer::persist);
      expectationComposers.forEach(InjectExpectationComposer.Composer::persist);
      findingComposers.forEach(FindingComposer.Composer::persist);
      findingOccurrenceComposers.forEach(FindingOccurrenceComposer.Composer::persist);
      injectDocumentRepository.saveAll(inject.getDocuments());
      return this;
    }

    @Override
    public Composer delete() {
      injectRepository.delete(inject);
      documentComposers.forEach(DocumentComposer.Composer::delete);
      tagComposers.forEach(TagComposer.Composer::delete);
      endpointComposers.forEach(EndpointComposer.Composer::delete);
      assetGroupComposers.forEach(AssetGroupComposer.Composer::delete);
      injectStatusComposers.ifPresent(InjectStatusComposer.Composer::delete);
      teamComposers.forEach(TeamComposer.Composer::delete);
      exerciseComposers.forEach(ExerciseComposer.Composer::delete);
      injectorContractComposer.ifPresent(InjectorContractComposer.Composer::delete);
      findingOccurrenceComposers.forEach(FindingOccurrenceComposer.Composer::delete);
      findingComposers.forEach(FindingComposer.Composer::delete);
      expectationComposers.forEach(InjectExpectationComposer.Composer::delete);
      return this;
    }

    @Override
    public Inject get() {
      return this.inject;
    }
  }

  public Composer forInject(Inject inject) {
    generatedItems.add(inject);
    return new Composer(inject);
  }

  public Composer forInject(Supplier<Inject> supplier) {
    Inject inject = supplier.get();
    generatedItems.add(inject);
    return new Composer(inject);
  }
}
