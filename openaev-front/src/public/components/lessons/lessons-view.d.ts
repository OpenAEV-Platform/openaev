export interface LessonsSource {
  id?: string;
  type?: string;
  name?: string;
  subtitle?: string;
  finalUserId?: string;
  isUserAbsent?: boolean;
  isPlayerViewAvailable?: boolean;
}

export interface LessonsViewPermissions {
  isLoggedIn: boolean;
  canAccess: boolean;
}

/** Answers keyed by `<questionId>_score`, `<questionId>_positive` and `<questionId>_negative`. */
export type LessonsAnswersValues = Record<string, string | number>;
