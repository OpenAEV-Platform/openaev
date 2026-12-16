package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Payload drafts: the content columns of {@code payloads} and of its child tables, under the same
 * names, types and constraints, with no version, content hash or injector contract. A later
 * migration that changes a content column of {@code payloads} or of its child tables changes the
 * same column here, in the same file. Only {@code payload_drafts} carries a tenant: its child and
 * link tables are reached through it, as the children of {@code payloads} are.
 */
@Component
public class V6_20261216100000000__Add_payload_drafts extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS payload_drafts (
            payload_draft_id VARCHAR(255) NOT NULL,
            tenant_id VARCHAR(255) NOT NULL,
            payload_type VARCHAR(255) NOT NULL,
            payload_name VARCHAR(255) NOT NULL,
            payload_description TEXT,
            payload_platforms TEXT[],
            payload_cleanup_executor VARCHAR(255),
            payload_cleanup_command TEXT,
            payload_elevation_required BOOLEAN DEFAULT false,
            payload_arguments JSON DEFAULT '[]'::json NOT NULL,
            payload_prerequisites JSON DEFAULT '[]'::json NOT NULL,
            payload_expectations TEXT[],
            payload_expected_security_platforms JSONB,
            payload_execution_arch VARCHAR(255) DEFAULT 'ALL_ARCHITECTURES' NOT NULL,
            command_executor VARCHAR(255),
            command_content TEXT,
            executable_file VARCHAR(255),
            file_drop_file VARCHAR(255),
            dns_resolution_hostname TEXT,
            network_traffic_ip_src TEXT,
            network_traffic_ip_dst TEXT,
            network_traffic_port_src INTEGER,
            network_traffic_port_dst INTEGER,
            network_traffic_protocol VARCHAR(255),
            ai_attack_engine VARCHAR(255),
            ai_attack_category VARCHAR(255),
            ai_attack_content TEXT,
            ai_attack_multi_turn JSONB,
            ai_attack_converters TEXT[],
            ai_attack_success_detector JSONB,
            draft_identity VARCHAR(255),
            draft_origin VARCHAR(255) NOT NULL,
            draft_copied_from VARCHAR(255),
            draft_copied_from_version VARCHAR(255),
            draft_copied_from_content_hash VARCHAR(64),
            draft_name VARCHAR(255) NOT NULL,
            draft_status VARCHAR(255) NOT NULL,
            draft_author VARCHAR(255),
            draft_reviewer VARCHAR(255),
            draft_review_comment TEXT,
            draft_published_payload VARCHAR(255),
            draft_rejected_from VARCHAR(255),
            draft_created_at TIMESTAMP WITH TIME ZONE DEFAULT now() NOT NULL,
            draft_updated_at TIMESTAMP WITH TIME ZONE DEFAULT now() NOT NULL,
            draft_submitted_at TIMESTAMP WITH TIME ZONE,
            draft_reviewed_at TIMESTAMP WITH TIME ZONE,
            CONSTRAINT payload_drafts_pkey PRIMARY KEY (payload_draft_id),
            CONSTRAINT payload_drafts_tenant_fk FOREIGN KEY (tenant_id)
              REFERENCES tenants (tenant_id) ON DELETE CASCADE,
            CONSTRAINT payload_drafts_executable_file_fk FOREIGN KEY (executable_file)
              REFERENCES documents (document_id) ON DELETE CASCADE,
            CONSTRAINT payload_drafts_file_drop_file_fk FOREIGN KEY (file_drop_file)
              REFERENCES documents (document_id) ON DELETE CASCADE,
            CONSTRAINT payload_drafts_identity_fk FOREIGN KEY (draft_identity)
              REFERENCES payload_identities (payload_identity_id) ON DELETE CASCADE,
            CONSTRAINT payload_drafts_copied_from_fk FOREIGN KEY (draft_copied_from)
              REFERENCES payloads (payload_id) ON DELETE SET NULL,
            CONSTRAINT payload_drafts_author_fk FOREIGN KEY (draft_author)
              REFERENCES users (user_id) ON DELETE SET NULL,
            CONSTRAINT payload_drafts_reviewer_fk FOREIGN KEY (draft_reviewer)
              REFERENCES users (user_id) ON DELETE SET NULL,
            CONSTRAINT payload_drafts_published_payload_fk FOREIGN KEY (draft_published_payload)
              REFERENCES payloads (payload_id) ON DELETE SET NULL,
            CONSTRAINT payload_drafts_rejected_from_fk FOREIGN KEY (draft_rejected_from)
              REFERENCES payload_drafts (payload_draft_id) ON DELETE SET NULL,
            CONSTRAINT payload_drafts_cleanup_cmd_consistency CHECK (
              (payload_cleanup_executor IS NULL AND payload_cleanup_command IS NULL)
              OR ((payload_cleanup_executor <> '') IS TRUE AND (payload_cleanup_command <> '') IS TRUE)),
            CONSTRAINT payload_drafts_cmd_consistency CHECK (
              (command_executor IS NULL AND command_content IS NULL)
              OR ((command_executor <> '') IS TRUE AND (command_content <> '') IS TRUE)),
            CONSTRAINT payload_drafts_arguments_no_json_envelope CHECK (
              payload_arguments IS NULL OR NOT (
                jsonb_typeof(payload_arguments::jsonb) = 'object'
                AND payload_arguments::jsonb ? 'type' AND payload_arguments::jsonb ? 'value'
                AND payload_arguments::jsonb ? 'null'
                AND payload_arguments::jsonb ->> 'type' = 'json')),
            CONSTRAINT payload_drafts_prerequisites_no_json_envelope CHECK (
              payload_prerequisites IS NULL OR NOT (
                jsonb_typeof(payload_prerequisites::jsonb) = 'object'
                AND payload_prerequisites::jsonb ? 'type' AND payload_prerequisites::jsonb ? 'value'
                AND payload_prerequisites::jsonb ? 'null'
                AND payload_prerequisites::jsonb ->> 'type' = 'json'))
          )
          """);
      for (String column :
          new String[] {
            "tenant_id",
            "executable_file",
            "file_drop_file",
            "draft_identity",
            "draft_copied_from",
            "draft_author",
            "draft_reviewer",
            "draft_published_payload",
            "draft_rejected_from"
          }) {
        statement.execute(
            "CREATE INDEX IF NOT EXISTS idx_payload_drafts_%s ON payload_drafts (%s)"
                .formatted(column, column));
      }

      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS payload_draft_detection_remediations (
            detection_remediation_id VARCHAR(255) NOT NULL,
            detection_remediation_payload_draft_id VARCHAR(255) NOT NULL,
            detection_remediation_security_platform VARCHAR(255) NOT NULL,
            detection_remediation_values TEXT,
            author_rule author_enum DEFAULT 'HUMAN' NOT NULL,
            detection_remediation_created_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            detection_remediation_updated_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            CONSTRAINT payload_draft_detection_remediations_pkey PRIMARY KEY (detection_remediation_id),
            CONSTRAINT payload_draft_detection_remediations_draft_fk
              FOREIGN KEY (detection_remediation_payload_draft_id)
              REFERENCES payload_drafts (payload_draft_id) ON DELETE CASCADE,
            CONSTRAINT payload_draft_detection_remediations_security_platform_fk
              FOREIGN KEY (detection_remediation_security_platform)
              REFERENCES assets (asset_id) ON DELETE CASCADE
          )
          """);
      statement.execute(
          "CREATE INDEX IF NOT EXISTS idx_payload_draft_detection_remediations_draft"
              + " ON payload_draft_detection_remediations (detection_remediation_payload_draft_id)");
      statement.execute(
          "CREATE INDEX IF NOT EXISTS idx_payload_draft_detection_remediations_security_platform"
              + " ON payload_draft_detection_remediations (detection_remediation_security_platform)");

      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS payload_draft_output_parsers (
            output_parser_id VARCHAR(255) NOT NULL,
            output_parser_payload_draft_id VARCHAR(255) NOT NULL,
            output_parser_mode VARCHAR(50) NOT NULL,
            output_parser_type VARCHAR(50) NOT NULL,
            output_parser_created_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            output_parser_updated_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            CONSTRAINT payload_draft_output_parsers_pkey PRIMARY KEY (output_parser_id),
            CONSTRAINT payload_draft_output_parsers_draft_fk FOREIGN KEY (output_parser_payload_draft_id)
              REFERENCES payload_drafts (payload_draft_id) ON DELETE CASCADE
          )
          """);
      statement.execute(
          "CREATE INDEX IF NOT EXISTS idx_payload_draft_output_parsers_draft"
              + " ON payload_draft_output_parsers (output_parser_payload_draft_id)");

      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS payload_draft_contract_output_elements (
            contract_output_element_id VARCHAR(255) NOT NULL,
            contract_output_element_output_parser_id VARCHAR(255) NOT NULL,
            contract_output_element_is_finding BOOLEAN DEFAULT true,
            contract_output_element_rule TEXT NOT NULL,
            contract_output_element_name VARCHAR(50) NOT NULL,
            contract_output_element_key VARCHAR(255) NOT NULL,
            contract_output_element_type VARCHAR(50) NOT NULL,
            contract_output_element_created_at TIMESTAMP(0) WITH TIME ZONE DEFAULT now(),
            contract_output_element_updated_at TIMESTAMP(0) WITH TIME ZONE DEFAULT now(),
            CONSTRAINT payload_draft_contract_output_elements_pkey
              PRIMARY KEY (contract_output_element_id),
            CONSTRAINT payload_draft_contract_output_elements_key_parser_unique
              UNIQUE (contract_output_element_key, contract_output_element_output_parser_id),
            CONSTRAINT payload_draft_contract_output_elements_parser_fk
              FOREIGN KEY (contract_output_element_output_parser_id)
              REFERENCES payload_draft_output_parsers (output_parser_id) ON DELETE CASCADE
          )
          """);
      statement.execute(
          "CREATE INDEX IF NOT EXISTS idx_payload_draft_contract_output_elements_parser"
              + " ON payload_draft_contract_output_elements"
              + " (contract_output_element_output_parser_id)");

      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS payload_draft_regex_groups (
            regex_group_id VARCHAR(255) NOT NULL,
            regex_group_contract_output_element_id VARCHAR(255) NOT NULL,
            regex_group_field VARCHAR(50) NOT NULL,
            regex_group_index_values VARCHAR(50) NOT NULL,
            regex_group_created_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            regex_group_updated_at TIMESTAMP WITH TIME ZONE DEFAULT now(),
            CONSTRAINT payload_draft_regex_groups_pkey PRIMARY KEY (regex_group_id),
            CONSTRAINT payload_draft_regex_groups_element_fk
              FOREIGN KEY (regex_group_contract_output_element_id)
              REFERENCES payload_draft_contract_output_elements (contract_output_element_id)
              ON DELETE CASCADE
          )
          """);
      statement.execute(
          "CREATE INDEX IF NOT EXISTS idx_payload_draft_regex_groups_element"
              + " ON payload_draft_regex_groups (regex_group_contract_output_element_id)");

      createLinkTable(
          statement,
          "payload_draft_contract_output_elements_tags",
          "contract_output_element_id",
          "payload_draft_contract_output_elements",
          "tag_id",
          "tags");
      createLinkTable(
          statement, "payload_drafts_tags", "payload_draft_id", "payload_drafts", "tag_id", "tags");
      createLinkTable(
          statement,
          "payload_drafts_attack_patterns",
          "payload_draft_id",
          "payload_drafts",
          "attack_pattern_id",
          "attack_patterns");
      createLinkTable(
          statement,
          "payload_drafts_domains",
          "payload_draft_id",
          "payload_drafts",
          "domain_id",
          "domains");
    }
  }

  private static void createLinkTable(
      Statement statement,
      String table,
      String ownerColumn,
      String ownerTable,
      String targetColumn,
      String targetTable)
      throws Exception {
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS %1$s (
          %2$s VARCHAR(255) NOT NULL,
          %4$s VARCHAR(255) NOT NULL,
          CONSTRAINT %1$s_pkey PRIMARY KEY (%2$s, %4$s),
          CONSTRAINT %1$s_owner_fk FOREIGN KEY (%2$s)
            REFERENCES %3$s (%2$s) ON DELETE CASCADE,
          CONSTRAINT %1$s_target_fk FOREIGN KEY (%4$s)
            REFERENCES %5$s (%4$s) ON DELETE CASCADE
        )
        """
            .formatted(table, ownerColumn, ownerTable, targetColumn, targetTable));
    statement.execute(
        "CREATE INDEX IF NOT EXISTS idx_%1$s_target ON %1$s (%2$s)".formatted(table, targetColumn));
  }
}
