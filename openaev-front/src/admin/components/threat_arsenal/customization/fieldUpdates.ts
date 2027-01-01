/** The fields a customized copy may change, as the backend names them. */
export type CustomizableField = 'COMMAND_EXECUTOR' | 'COMMAND_CONTENT' | 'CLEANUP_EXECUTOR' | 'CLEANUP_COMMAND' | 'PLATFORMS' | 'ARGUMENTS' | 'PREREQUISITES';

export const CUSTOMIZABLE_FIELD_LABELS: Record<CustomizableField, string> = {
  COMMAND_EXECUTOR: 'Executor',
  COMMAND_CONTENT: 'Command',
  CLEANUP_EXECUTOR: 'Cleanup executor',
  CLEANUP_COMMAND: 'Cleanup command',
  PLATFORMS: 'Platforms',
  ARGUMENTS: 'Arguments',
  PREREQUISITES: 'Prerequisites',
};

/** The action form field of each field a customized copy may change. */
export const CUSTOMIZABLE_FORM_FIELDS: Record<CustomizableField, string> = {
  COMMAND_EXECUTOR: 'command_executor',
  COMMAND_CONTENT: 'command_content',
  CLEANUP_EXECUTOR: 'action_cleanup_executor',
  CLEANUP_COMMAND: 'action_cleanup_command',
  PLATFORMS: 'action_platforms',
  ARGUMENTS: 'action_arguments',
  PREREQUISITES: 'action_prerequisites',
};
