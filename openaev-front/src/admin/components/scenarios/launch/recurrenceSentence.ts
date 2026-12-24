import { type useFormatter } from '../../../../components/i18n';
import { Cron, type CronField } from '../../../../utils/period/Cron';
import handle from '../../../../utils/period/Period';
import { type PeriodExpressionHandler } from '../../../../utils/period/PeriodExpressionHandler';
import { type LaunchTarget } from './launchTarget';

type Formatter = Pick<ReturnType<typeof useFormatter>, 't' | 'locale' | 'fld'>;

const isAny = (field?: CronField) => field?.field_expression === '*' || field?.field_expression === '?';

// Only the first letter: day and month names keep theirs.
const lowerFirst = (text: string) => `${text.charAt(0).toLowerCase()}${text.slice(1)}`;

// cronstrue only gives the time of a daily schedule ("At 09:00 AM"), which reads as a single run.
const isDailyCron = (period: PeriodExpressionHandler) => period instanceof Cron
  && !!period.getHours()?.isPureNumeric()
  && [period.getMonthdays(), period.getMonths(), period.getWeekdays()].every(isAny);

// Launching a waiting scenario moves a missing or past start to the launch, and the end by as much
// (ScenarioService.releaseFromApproval).
const boundsAfterLaunch = ({ recurrenceStartDate, recurrenceEndDate }: LaunchTarget) => {
  const now = new Date();
  const start = recurrenceStartDate ? new Date(recurrenceStartDate) : now;
  const shift = Math.max(now.getTime() - start.getTime(), 0);
  return {
    start: new Date(start.getTime() + shift).toISOString(),
    end: recurrenceEndDate && new Date(new Date(recurrenceEndDate).getTime() + shift).toISOString(),
  };
};

// The schedule a scenario keeps once launched, or null when its expression cannot be put into words.
const recurrenceSentence = (scenario: LaunchTarget, { t, locale, fld }: Formatter) => {
  const period = handle(scenario.recurrence);
  if (!period?.isValid()) {
    return null;
  }
  let frequency = period.toTranslatableStringArray(locale).map(element => t(element)).join(' ');
  if (isDailyCron(period)) {
    frequency = `${t('every_masc_singular')} ${t('days_singular')} ${lowerFirst(frequency)}`;
  }
  const { start, end } = boundsAfterLaunch(scenario);
  const bounds = end
    ? `${t('recurrence_from')} ${fld(start)} ${t('recurrence_to')} ${fld(end)}`
    : `${t('recurrence_starting_from')} ${fld(start)}`;
  return `${lowerFirst(frequency)} ${bounds}`;
};

export default recurrenceSentence;
