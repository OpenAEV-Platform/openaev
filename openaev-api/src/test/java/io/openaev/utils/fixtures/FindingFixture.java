package io.openaev.utils.fixtures;

import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Tenant;
import java.util.UUID;

public class FindingFixture {

  private static Finding newFinding() {
    Finding finding = new Finding();
    finding.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return finding;
  }

  public static final String TEXT_FIELD = "text_field";
  public static final String IPV6_FIELD = "ipv6_field";
  public static final String CREDENTIALS_FIELD = "credentials_field";
  public static final String PASSWORD_POLICY_FIELD = "password_policy_field";
  public static final String ACCOUNT_FIELD = "account_field";
  public static final String CREDENTIALS_USERNAME = "admin";
  public static final String CREDENTIALS_PASSWORD = "motdepasse";

  /** The contract output field an occurrence of a fixture finding of this type is recorded with. */
  public static String defaultFieldOf(ContractOutputType type) {
    return switch (type) {
      case IPv6 -> IPV6_FIELD;
      case Credentials -> CREDENTIALS_FIELD;
      case PasswordPolicy -> PASSWORD_POLICY_FIELD;
      case KerberoastableAccount, AsreproastableAccount -> ACCOUNT_FIELD;
      default -> TEXT_FIELD;
    };
  }

  public static Finding createDefaultTextFinding() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.Text);
    finding.setName("Text");
    finding.setValue("text_value");
    return finding;
  }

  public static Finding createDefaultTextFindingWithRandomValue() {
    Finding finding = createDefaultTextFinding();
    finding.setValue(UUID.randomUUID().toString());
    return finding;
  }

  public static Finding createDefaultCveFindingWithRandomTitle() {
    String cveName =
        "CVE-%d-%d"
            .formatted(Math.round(Math.random() * 1000), Math.round(Math.random() * 1000000));
    Finding finding = newFinding();
    finding.setType(ContractOutputType.CVE);
    finding.setName("vulnerability");
    finding.setValue(cveName);
    return finding;
  }

  /** A weakness finding (not a CVE) with a unique value, as WeaknessOutputProcessor stores it. */
  public static Finding createDefaultWeaknessFindingWithRandomValue() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.Weakness);
    finding.setName("weakness");
    finding.setValue("weak certificate " + UUID.randomUUID());
    return finding;
  }

  public static Finding createDefaultIPV6Finding() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.IPv6);
    finding.setName("Ipv6");
    finding.setValue("2001:0000:130F:0000:0000:09C0:876A:130B");
    return finding;
  }

  public static Finding createCredentialsFinding(String value) {
    Finding finding = createDefaultFindingCredentials();
    finding.setValue(value);
    return finding;
  }

  public static Finding createDefaultFindingCredentials() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.Credentials);
    finding.setName("Credentials");
    finding.setValue("admin:admin");
    return finding;
  }

  /**
   * Credentials whose password differs from the username, unlike {@code admin:admin}: a search on
   * the password then cannot match the readable username instead, so it tells whether the secret
   * itself is searchable.
   */
  public static Finding createFindingCredentialsWithDistinctPassword() {
    Finding finding = createDefaultFindingCredentials();
    finding.setValue(CREDENTIALS_USERNAME + ":" + CREDENTIALS_PASSWORD);
    return finding;
  }

  public static Finding createDefaultPasswordPolicyFinding() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.PasswordPolicy);
    finding.setName("Password policy");
    finding.setValue("Minimum password length: 8");
    return finding;
  }

  public static Finding createDefaultKerberoastableAccountFinding() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.KerberoastableAccount);
    finding.setName("Kerberoastable account");
    finding.setValue("svc_sqlserver");
    return finding;
  }

  public static Finding createDefaultAsreproastableAccountFinding() {
    Finding finding = newFinding();
    finding.setType(ContractOutputType.AsreproastableAccount);
    finding.setName("AS-REP roastable account");
    finding.setValue("jdoe_nopreauth");
    return finding;
  }
}
