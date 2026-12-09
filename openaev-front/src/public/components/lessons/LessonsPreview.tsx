import { Button } from '@filigran/design-system';
import { Grid, Paper, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { FormProvider, useForm } from 'react-hook-form';
import { Link } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import Empty from '../../../components/Empty';
import SliderFieldController from '../../../components/fields/SliderFieldController';
import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import Loader from '../../../components/Loader';
import { type LessonsCategory, type LessonsQuestion } from '../../../utils/api-types';
import { ascendBy } from '../../../utils/Sorting';
import { type LessonsAnswersValues, type LessonsSource, type LessonsViewPermissions } from './lessons-view';

const useStyles = makeStyles()(() => ({
  root: {
    position: 'relative',
    flexGrow: 1,
    padding: 60,
  },
  logo: {
    width: 100,
    margin: '0px 0px 10px 0px',
  },
  container: {
    margin: '0 auto',
    width: '90%',
  },
  paper: {
    position: 'relative',
    padding: '10px 15px 20px 15px',
    overflow: 'hidden',
  },
}));

interface Props {
  source: LessonsSource;
  lessonsCategories: LessonsCategory[];
  lessonsQuestions: LessonsQuestion[];
  permissions: LessonsViewPermissions;
}

const LessonsPreview = ({ source, lessonsCategories, lessonsQuestions, permissions }: Props) => {
  const theme = useTheme();
  const { classes } = useStyles();
  const { t } = useFormatter();

  // Preview only: nothing is validated nor sent (the submit button is disabled)
  const methods = useForm<LessonsAnswersValues>();
  const sortCategories = (items: LessonsCategory[]) => items.toSorted(ascendBy('lessons_category_order'));
  const sortQuestions = (items: LessonsQuestion[]) => items.toSorted(ascendBy('lessons_question_order'));
  const sortedCategories = sortCategories(lessonsCategories);
  if (source) {
    return (
      <div className={classes.root}>
        {permissions.isLoggedIn && permissions.canAccess && source.isPlayerViewAvailable && (
          <Button
            asChild
            priority="secondary"
            style={{
              position: 'absolute',
              top: 20,
              right: 20,
            }}
          >
            <Link to={`/lessons/${source.type}/${source.id}?user=${source.finalUserId}&preview=false`}>
              {t('Switch to player mode')}
            </Link>
          </Button>
        )}
        {permissions.isLoggedIn && permissions.canAccess && (
          <Button
            asChild
            priority="secondary"
            style={{
              position: 'absolute',
              top: 20,
              left: 20,
            }}
          >
            <Link to={`/admin/${source.type}s/${source.id}/lessons`}>
              {t('Back to administration')}
            </Link>
          </Button>
        )}
        <div className={classes.container}>
          <div style={{
            margin: '0 auto',
            textAlign: 'center',
          }}
          >
            <img src={theme.logo} alt="logo" className={classes.logo} />
          </div>
          <Typography
            variant="h1"
            style={{
              textAlign: 'center',
              fontSize: 40,
            }}
          >
            {source.name}
          </Typography>
          <Typography
            variant="h2"
            style={{ textAlign: 'center' }}
          >
            {source.subtitle}
          </Typography>
          {lessonsCategories.length === 0 && (
            <div style={{ marginTop: 150 }}>
              <Empty
                message={t(
                  `No lessons learned categories in this ${source.type} yet.`,
                )}
              />
            </div>
          )}
        </div>
        <FormProvider {...methods}>
          <form id="lessonsAnswersForm" noValidate onSubmit={methods.handleSubmit(() => {})}>
            {sortedCategories.map((category) => {
              const questions = sortQuestions(
                lessonsQuestions.filter(
                  n => n.lessons_question_category === category.lessonscategory_id,
                ),
              );
              return (
                <div
                  key={category.lessonscategory_id}
                  style={{ marginTop: 70 }}
                >
                  <Typography variant="h2">
                    {category.lessons_category_name}
                  </Typography>
                  {questions.map((question) => {
                    return (
                      <Paper
                        key={question.lessonsquestion_id}
                        variant="outlined"
                        classes={{ root: classes.paper }}
                        style={{ marginTop: 14 }}
                      >
                        <Grid
                          container
                          spacing={3}
                          style={{ marginTop: 14 }}
                        >
                          <Grid size={3}>
                            <Typography
                              variant="h4"
                              style={{ marginBottom: 15 }}
                            >
                              {t('Question')}
                            </Typography>
                            <Typography variant="body1">
                              <strong>
                                {question.lessons_question_content}
                              </strong>
                            </Typography>
                            <Typography variant="body2">
                              {question.lessons_question_explanation
                                || t('No explanation')}
                            </Typography>
                          </Grid>
                          <Grid size={3}>
                            <Typography
                              variant="h4"
                              style={{ marginBottom: 15 }}
                            >
                              {t('Global evaluation')}
                            </Typography>
                            <Typography variant="body1">
                              {t(
                                'Your overall evaluation about this question.',
                              )}
                            </Typography>
                            <SliderFieldController
                              name={`${question.lessonsquestion_id}_score`}
                              ariaLabel={t('Global evaluation')}
                              step={10}
                              min={0}
                              max={100}
                            />
                          </Grid>
                          <Grid size={3}>
                            <Typography variant="h4">
                              {t('What worked well')}
                            </Typography>
                            <TextFieldController
                              style={{ marginTop: 10 }}
                              name={`${question.lessonsquestion_id}_positive`}
                              label={t('Comment (optional)')}
                              multiline
                              rows={2}
                            />
                          </Grid>
                          <Grid size={3}>
                            <Typography variant="h4">
                              {t('What didn\'t work well')}
                            </Typography>
                            <TextFieldController
                              style={{ marginTop: 10 }}
                              name={`${question.lessonsquestion_id}_negative`}
                              label={t('Comment (optional)')}
                              multiline
                              rows={2}
                            />
                          </Grid>
                        </Grid>
                      </Paper>
                    );
                  })}
                </div>
              );
            })}
            <div style={{
              margin: '50px auto',
              textAlign: 'center',
            }}
            >
              <Button type="button" disabled>
                {t('Submit')}
              </Button>
            </div>
          </form>
        </FormProvider>
      </div>
    );
  }
  return <Loader />;
};

export default LessonsPreview;
