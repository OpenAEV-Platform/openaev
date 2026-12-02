package io.openaev.injectors.email;

import static io.openaev.helper.SupportedLanguage.en;
import static io.openaev.helper.SupportedLanguage.fr;
import static io.openaev.injector_contract.Contract.executableContract;
import static io.openaev.injector_contract.ContractCardinality.Multiple;
import static io.openaev.injector_contract.ContractCardinality.One;
import static io.openaev.injector_contract.ContractDef.contractBuilder;
import static io.openaev.injector_contract.ContractVariable.variable;
import static io.openaev.injector_contract.fields.ContractAttachment.attachmentField;
import static io.openaev.injector_contract.fields.ContractCheckbox.checkboxField;
import static io.openaev.injector_contract.fields.ContractExpectations.expectationsField;
import static io.openaev.injector_contract.fields.ContractTeam.teamField;
import static io.openaev.injector_contract.fields.ContractText.textField;
import static io.openaev.injector_contract.fields.ContractTextArea.richTextareaField;

import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Variable.VariableType;
import io.openaev.expectation.ExpectationBuilderService;
import io.openaev.injector_contract.*;
import io.openaev.injector_contract.fields.ContractElement;
import io.openaev.injector_contract.fields.ContractExpectations;
import io.openaev.injector_contract.variables.VariableHelper;
import io.openaev.rest.domain.enums.PresetDomain;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EmailContract extends Contractor {

  private final ExpectationBuilderService expectationBuilderService;

  public static final String TYPE = "openaev_email";
  public static final String EMAIL_DEFAULT = "138ad8f8-32f8-4a22-8114-aaa12322bd09";
  public static final String EMAIL_GLOBAL = "2790bd39-37d4-4e39-be7e-53f3ca783f86";

  @Override
  public String getType() {
    return TYPE;
  }

  @Override
  public ContractConfig getConfig() {
    return new ContractConfig(
        TYPE, Map.of(en, "Email", fr, "Email"), "#cddc39", "#cddc39", "/img/email.png");
  }

  @Override
  public List<Contract> contracts() {
    // variables
    ContractVariable documentUriVariable =
        variable(
            "document_uri",
            "Http user link to upload the document (only for document expectation)",
            VariableType.String,
            One);
    // Contracts
    // The agent hijacking expectation is hidden in the UI and not created while its preview
    // feature is disabled (see InjectExpectationService#isCreationEnabled).
    ContractExpectations expectationsField =
        expectationsField(
            List.of(
                this.expectationBuilderService.buildManualExpectation(),
                this.expectationBuilderService.buildAgentHijackingExpectation()));
    ContractConfig contractConfig = getConfig();
    // Standard contract
    List<ContractElement> standardInstance =
        contractBuilder()
            .optional(teamField(Multiple))
            .optional(textField("recipients", "Recipients"))
            .mandatory(textField("subject", "Subject"))
            .mandatory(richTextareaField("body", "Body"))
            .optional(checkboxField("encrypted", "Encrypted", false))
            .optional(attachmentField(Multiple))
            .optional(expectationsField)
            .build();
    Contract standardEmail =
        executableContract(
            contractConfig,
            EMAIL_DEFAULT,
            Map.of(en, "Send individual mails", fr, "Envoyer des mails individuels"),
            standardInstance,
            List.of(Endpoint.PLATFORM_TYPE.Service),
            false,
            Set.of(PresetDomain.getEmailInfiltration(), PresetDomain.getTabletop()));
    standardEmail.addVariable(documentUriVariable);
    // Global contract
    List<ContractElement> globalInstance =
        contractBuilder()
            .optional(teamField(Multiple))
            .optional(textField("recipients", "Recipients"))
            .mandatory(textField("subject", "Subject"))
            .mandatory(richTextareaField("body", "Body"))
            .optional(attachmentField(Multiple))
            .optional(expectationsField)
            .build();
    Contract globalEmail =
        executableContract(
            contractConfig,
            EMAIL_GLOBAL,
            Map.of(en, "Send multi-recipients mail", fr, "Envoyer un mail multi-destinataires"),
            globalInstance,
            List.of(Endpoint.PLATFORM_TYPE.Service),
            false,
            Set.of(PresetDomain.getEmailInfiltration(), PresetDomain.getTabletop()));
    globalEmail.addVariable(documentUriVariable);
    // A single mail is sent to all recipients at once, so per-user variables cannot be resolved
    // and must not be advertised in the available variables cheat sheet. The filtering is done
    // here (openaev-framework is deprecated and must not grow new API like removeVariable).
    globalEmail
        .getVariables()
        .removeIf(contractVariable -> VariableHelper.USER.equals(contractVariable.getKey()));
    return List.of(standardEmail, globalEmail);
  }

  @Override
  public ContractorIcon getIcon() {
    InputStream iconStream = getClass().getResourceAsStream("/img/icon-email.png");
    return new ContractorIcon(iconStream);
  }
}
