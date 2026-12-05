package io.openaev.utils.fixtures.composers;

import static io.openaev.injectors.challenge.ChallengeContract.CHALLENGE_PUBLISH;
import static io.openaev.injectors.channel.ChannelContract.CHANNEL_PUBLISH;
import static io.openaev.injectors.email.EmailContract.EMAIL_DEFAULT;
import static io.openaev.injectors.email.EmailContract.EMAIL_GLOBAL;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.injectors.challenge.model.ChallengeContent;
import io.openaev.injectors.channel.model.ChannelContent;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class InjectorContractComposer extends ComposerBase<InjectorContract> {

  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private ObjectMapper objectMapper;

  public class Composer extends TenantInnerComposerBase<InjectorContract> {
    private final List<String> WELL_KNOWN_CONTRACT_IDS =
        List.of(CHALLENGE_PUBLISH, CHANNEL_PUBLISH, EMAIL_DEFAULT, EMAIL_GLOBAL);

    private final InjectorContract injectorContract;
    private final List<AttackPatternComposer.Composer> attackPatternComposer = new ArrayList<>();
    private final List<VulnerabilityComposer.Composer> vulnerabilityComposer = new ArrayList<>();
    private Optional<PayloadComposer.Composer> payloadComposer = Optional.empty();
    private final List<ChallengeComposer.Composer> challengeComposers = new ArrayList<>();
    private final List<ArticleComposer.Composer> articleComposers = new ArrayList<>();
    private final List<DomainComposer.Composer> domainComposers = new ArrayList<>();
    private final List<TagComposer.Composer> tagComposers = new ArrayList<>();

    public Composer(InjectorContract injectorContract) {
      this.injectorContract = injectorContract;
    }

    public Composer withTenant(Tenant tenant) {
      chooseTenant(tenant);
      return this;
    }

    public Composer withPayload(PayloadComposer.Composer payloadComposer) {
      if (!this.articleComposers.isEmpty() || !this.challengeComposers.isEmpty()) {
        throw new IllegalStateException("Inject already has a type");
      }
      this.payloadComposer = Optional.of(payloadComposer);
      this.injectorContract.setPayload(payloadComposer.get());
      return this;
    }

    public Composer withTag(TagComposer.Composer tagComposer) {
      tagComposers.add(tagComposer);
      Set<Tag> tempTags = injectorContract.getTags();
      tempTags.add(tagComposer.get());
      injectorContract.setTags(tempTags);
      return this;
    }

    public Composer withDomain(DomainComposer.Composer domainWrapper) {
      this.domainComposers.add(domainWrapper);
      Set<Domain> tempDomains = injectorContract.getDomains();
      tempDomains.add(domainWrapper.get());
      injectorContract.setDomains(tempDomains);
      return this;
    }

    public Composer withAttackPattern(AttackPatternComposer.Composer attackPatternComposer) {
      this.attackPatternComposer.add(attackPatternComposer);
      List<AttackPattern> tempAttackPattern = this.injectorContract.getAttackPatterns();
      tempAttackPattern.add(attackPatternComposer.get());
      this.injectorContract.setAttackPatterns(tempAttackPattern);
      return this;
    }

    public Composer withVulnerability(VulnerabilityComposer.Composer cveComposer) {
      this.vulnerabilityComposer.add(cveComposer);
      Set<Vulnerability> tempVulnerability = this.injectorContract.getVulnerabilities();
      tempVulnerability.add(cveComposer.get());
      this.injectorContract.setVulnerabilities(tempVulnerability);
      return this;
    }

    public Composer withChallenge(ChallengeComposer.Composer challengeComposer) {
      if (this.payloadComposer.isPresent() || !this.articleComposers.isEmpty()) {
        throw new IllegalStateException("Inject already has a type");
      }
      // hack the wrapped object to match the well-known CHALLENGE_PUBLISH characteristics
      InjectorContract challengeInjectorContract =
          injectorContractRepository.findById(CHALLENGE_PUBLISH).orElseThrow();
      this.injectorContract.setId(challengeInjectorContract.getId());
      this.injectorContract.setContent(challengeInjectorContract.getContent());
      this.injectorContract.setConvertedContent(challengeInjectorContract.getConvertedContent());
      this.injectorContract.clearInjectors();
      this.injectorContract.addInjectors(challengeInjectorContract.getInjectors());
      this.injectorContract.setPlatforms(challengeInjectorContract.getPlatforms());
      this.injectorContract.setUpdatedAt(challengeInjectorContract.getUpdatedAt());
      this.injectorContract.setCreatedAt(challengeInjectorContract.getCreatedAt());

      this.challengeComposers.add(challengeComposer);
      return this;
    }

    public Composer withArticle(ArticleComposer.Composer articleComposer) {
      if (this.payloadComposer.isPresent() || !this.challengeComposers.isEmpty()) {
        throw new IllegalStateException("Inject already has a type");
      }

      InjectorContract articleInjectorContract =
          injectorContractRepository.findById(CHANNEL_PUBLISH).orElseThrow();
      this.injectorContract.setId(articleInjectorContract.getId());
      this.injectorContract.setContent(articleInjectorContract.getContent());
      this.injectorContract.setConvertedContent(articleInjectorContract.getConvertedContent());
      this.injectorContract.clearInjectors();
      this.injectorContract.addInjector(articleInjectorContract.getFirstInjector());
      this.injectorContract.setPlatforms(articleInjectorContract.getPlatforms());
      this.injectorContract.setUpdatedAt(articleInjectorContract.getUpdatedAt());
      this.injectorContract.setCreatedAt(articleInjectorContract.getCreatedAt());

      this.articleComposers.add(articleComposer);
      return this;
    }

    public Composer withInjector(Injector injector) {
      // Leave the existing join row untouched only when the contract is already linked to exactly
      // this injector AND that link carries the contract's current id. This preserves a managed
      // well-known contract's link (re-adding it would orphan-delete then re-insert the same
      // composite id, colliding in the session with EntityExistsException), while still rebuilding
      // a stale link left by a fixture that linked the injector before the contract id was set (the
      // link would otherwise point at the pre-setId contract id and violate the join foreign key).
      List<InjectorInjectorContract> links = this.injectorContract.getInjectorLinks();
      boolean alreadyCurrentlyLinked =
          links.size() == 1
              && Objects.equals(links.get(0).getInjectorId(), injector.getId())
              && Objects.equals(
                  links.get(0).getInjectorContractId(), this.injectorContract.getId());
      if (!alreadyCurrentlyLinked) {
        this.injectorContract.clearInjectors();
        this.injectorContract.addInjector(injector);
      }
      return this;
    }

    public ObjectNode getInjectContent() {
      if (payloadComposer.isPresent()) {
        return objectMapper.createObjectNode();
      }

      if (!challengeComposers.isEmpty()) {
        // Challenges may not be persisted at this point, hence may not have IDs
        ChallengeContent cc = new ChallengeContent();
        cc.setChallenges(
            challengeComposers.stream().map(composer -> composer.get().getId()).toList());
        return objectMapper.valueToTree(cc);
      }

      if (!articleComposers.isEmpty()) {
        ChannelContent cc = new ChannelContent();
        cc.setArticles(articleComposers.stream().map(composer -> composer.get().getId()).toList());
        return objectMapper.valueToTree(cc);
      }

      return objectMapper.createObjectNode();
    }

    @Override
    public Composer persist() {
      // The payload, the attack patterns, the vulnerabilities, the domains and the tags take the
      // tenant of the contract unless the test chose another one for them.
      Tenant tenant = resolveTenant();
      payloadComposer.ifPresent(composer -> composer.inheritTenant(tenant));
      attackPatternComposer.forEach(composer -> composer.inheritTenant(tenant));
      vulnerabilityComposer.forEach(composer -> composer.inheritTenant(tenant));
      domainComposers.forEach(composer -> composer.inheritTenant(tenant));
      tagComposers.forEach(composer -> composer.inheritTenant(tenant));
      domainComposers.forEach(DomainComposer.Composer::persist);
      tagComposers.forEach(TagComposer.Composer::persist);
      payloadComposer.ifPresent(PayloadComposer.Composer::persist);
      challengeComposers.forEach(ChallengeComposer.Composer::persist);
      articleComposers.forEach(ArticleComposer.Composer::persist);
      attackPatternComposer.forEach(AttackPatternComposer.Composer::persist);
      vulnerabilityComposer.forEach(VulnerabilityComposer.Composer::persist);
      if (!WELL_KNOWN_CONTRACT_IDS.contains(injectorContract.getId())) {
        linkInjectorsInTheTenantOfTheContract(tenant);
        // Persist injectors first — they are the owning side of the ManyToMany
        // join table. Before the ManyToOne→ManyToMany migration, the FK on
        // injectors_contracts forced implicit persistence; now it must be explicit.
        for (Injector injector : new ArrayList<>(injectorContract.getInjectors())) {
          if (!entityManager.contains(injector)) {
            entityManager.persist(injector);
          }
        }
        entityManager.persist(injectorContract);
        for (Injector injector : new ArrayList<>(injectorContract.getInjectors())) {
          injector.linkContract(injectorContract);
        }
      }
      return this;
    }

    /**
     * The fixtures link the contract to an injector of the default tenant before the contract has
     * its tenant, and a link names one tenant for both of its keys. A contract of another tenant
     * rebuilds its links before it is persisted. An injector the fixture built for this contract
     * and nobody persisted takes the tenant of the contract; an injector already persisted is
     * shared and is not re-stamped, so it is refused when it belongs to another tenant than the
     * contract.
     */
    private void linkInjectorsInTheTenantOfTheContract(Tenant tenant) {
      boolean linkedInAnotherTenant =
          injectorContract.getInjectorLinks().stream()
              .anyMatch(link -> !tenant.getId().equals(link.getTenantId()));
      if (!linkedInAnotherTenant) {
        return;
      }
      List<Injector> injectors = new ArrayList<>(injectorContract.getInjectors());
      injectorContract.clearInjectors();
      for (Injector injector : injectors) {
        if (!entityManager.contains(injector)) {
          injector.setTenantId(tenant.getId());
        }
        injectorContract.addInjector(injector);
      }
    }

    @Override
    public Composer delete() {
      // The contract first: deleting what it references first leaves the session inconsistent.
      if (!WELL_KNOWN_CONTRACT_IDS.contains(injectorContract.getId())) {
        injectorContractRepository.delete(injectorContract);
      }
      payloadComposer.ifPresent(PayloadComposer.Composer::delete);
      tagComposers.forEach(TagComposer.Composer::delete);
      domainComposers.forEach(DomainComposer.Composer::delete);
      challengeComposers.forEach(ChallengeComposer.Composer::delete);
      articleComposers.forEach(ArticleComposer.Composer::delete);
      attackPatternComposer.forEach(AttackPatternComposer.Composer::delete);
      vulnerabilityComposer.forEach(VulnerabilityComposer.Composer::delete);
      return this;
    }

    @Override
    public InjectorContract get() {
      return this.injectorContract;
    }
  }

  public Composer forInjectorContract(InjectorContract injectorContract) {
    this.generatedItems.add(injectorContract);
    return new Composer(injectorContract);
  }
}
