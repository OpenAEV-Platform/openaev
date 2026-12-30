import { type useFormatter } from '../../components/i18n';
import { Cron, type CronField } from './Cron';
import handle from './Period';
import { type PeriodExpressionHandler } from './PeriodExpressionHandler';

type Formatter = Pick<ReturnType<typeof useFormatter>, 't' | 'locale' | 'fld'>;

interface Bounds {
  start?: string;
  end?: string;
}

const isAny = (field?: CronField) => field?.field_expression === '*' || field?.field_expression === '?';

// Only the first letter: day and month names keep theirs.
export const lowerFirst = (text: string) => `${text.charAt(0).toLowerCase()}${text.slice(1)}`;

// cronstrue only gives the time of a daily schedule ("At 09:00 AM"), which reads as a single run.
const isDailyCron = (period: PeriodExpressionHandler) => period instanceof Cron
  && !!period.getHours()?.isPureNumeric()
  && [period.getMonthdays(), period.getMonths(), period.getWeekdays()].every(isAny);

// A schedule in words with its bounds, or null when its expression cannot be put into words. A missing bound
// is left out: schedules can be open-ended.
const scheduleSentence = (expression: string | undefined, { start, end }: Bounds, { t, locale, fld }: Formatter) => {
  const period = handle(expression);
  if (!period?.isValid()) {
    return null;
  }
  let sentence = period.toTranslatableStringArray(locale).map(element => t(element)).join(' ');
  if (isDailyCron(period)) {
    sentence = `${t('every_masc_singular')} ${t('days_singular')} ${lowerFirst(sentence)}`;
  }
  if (start) {
    sentence += ` ${t(end ? 'recurrence_from' : 'recurrence_starting_from')} ${fld(start)}`;
  }
  if (end) {
    sentence += ` ${t('recurrence_to')} ${fld(end)}`;
  }
  return sentence;
};

export default scheduleSentence;
