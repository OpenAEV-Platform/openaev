import { type ImportRowReason } from '../../../../components/common/import/import-report-types';
import { type Translate } from '../../../../components/i18n';
import markingDefinitionImportReasons, { type MarkingDefinitionImportReason } from '../../settings/marking_definitions/marking-definition-import-reasons';

// An endpoint is skipped either for one of its own cells or for one of its markings. A marking
// reason carries `marking_type` and `marking_definition` (EndpointImportDecider): its sentence is
// the one of the marking import, after the marking's name.
const endpointImportReasons = (t: Translate): Record<ImportRowReason, MarkingDefinitionImportReason> => {
  const markingReasons = markingDefinitionImportReasons(t);

  const endpointSentence = (reason: ImportRowReason, params: Record<string, string>): string | null => {
    if (reason === 'INSUFFICIENT_ACCESS') {
      if (params.missing_capability === 'MANAGE_MARKING_ASSIGNMENT') {
        return t('Placing markings on an endpoint needs the capability to assign markings.');
      }
      if (params.missing_capability === 'MANAGE_MARKING_DEFINITION') {
        return t('This marking does not exist here, and creating it needs the capability to manage marking definitions.');
      }
      if (params.cannot_assign !== undefined) {
        return t('You would no longer see this endpoint: none of your groups would hold this marking.');
      }
    }
    if (reason === 'MISSING_FIELD' && params.column === 'asset_name') {
      return t('The name of the endpoint is required.');
    }
    if (reason === 'INVALID_VALUE' && params.marking_type === undefined) {
      if (params.column === 'asset_marking_definitions') {
        return t('The markings must be a JSON list, as the endpoint export writes them.');
      }
      if (params.column === 'asset_subcategory') {
        return t('The subcategory does not belong to the category.');
      }
      if (params.column === 'asset_hostname') {
        return t('The hostname must be a valid host name: letters, digits, hyphens and dots, without spaces.');
      }
      if (params.column === 'asset_ips') {
        return t('The IP addresses must be a JSON list of valid IPv4 or IPv6 addresses.');
      }
      if (params.column === 'asset_tags') {
        return t('The tags must be a JSON list of tags, each with a name, as the endpoint export writes them.');
      }
      if (params.column === 'asset_mac_addresses') {
        return t('The MAC addresses must be a JSON list, as the endpoint export writes them.');
      }
      return t('This row could not be read: check its platform, architecture and category.');
    }
    return markingReasons[reason].message(params);
  };

  const withEndpointSentences = (reason: ImportRowReason): MarkingDefinitionImportReason => ({
    ...markingReasons[reason],
    message: (params) => {
      const sentence = endpointSentence(reason, params);
      return params.marking_definition === undefined || sentence === null
        ? sentence
        : `${params.marking_definition} — ${sentence}`;
    },
  });

  return {
    MISSING_FIELD: withEndpointSentences('MISSING_FIELD'),
    VALUE_TOO_LONG: withEndpointSentences('VALUE_TOO_LONG'),
    INVALID_VALUE: withEndpointSentences('INVALID_VALUE'),
    CONFLICT: withEndpointSentences('CONFLICT'),
    INSUFFICIENT_ACCESS: withEndpointSentences('INSUFFICIENT_ACCESS'),
  };
};

export default endpointImportReasons;
