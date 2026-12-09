import { Button } from '@filigran/design-system';
import { Dialog, DialogActions, DialogContent, DialogContentText, Grid, Paper, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useContext, useEffect, useMemo, useRef, useState } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { Link } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import { ViewLessonContext } from '../../../admin/components/common/Context';
import Transition from '../../../components/common/Transition';
import Empty from '../../../components/Empty';
import SliderFieldController from '../../../components/fields/SliderFieldController';
import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import Loader from '../../../components/Loader';
import { type LessonsAnswer, type LessonsAnswerCreateInput, type LessonsCategory, type LessonsQuestion } from '../../../utils/api-types';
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
  lessonsAnswers: LessonsAnswer[];
  permissions: LessonsViewPermissions;
}

const LessonsPlayer = ({ source, lessonsCategories, lessonsQuestions, lessonsAnswers, permissions }: Props) => {
  const theme = useTheme();
  const { classes } = useStyles();
  const { t } = useFormatter();
  const [openValidate, setOpenValidate] = useState(false);

  // Context
  const { onAddLessonsAnswers, onFetchPlayerLessonsAnswers } = useContext(ViewLessonContext);

  // The slider of a question the player never moved is not an answer: only moved sliders are sent.
  const movedScores = useRef(new Set<string>());

  const submitForm = (data: LessonsAnswersValues) => {
    // A question is answered when its slider moved or one of its comments is not empty
    const isFilled = (key: string) => (key.endsWith('_score') ? movedScores.current.has(key) : data[key] !== '' && data[key] !== undefined);
    const answeredIds = new Set(Object.keys(data).filter(isFilled).map(key => key.split('_')[0]));
    return Promise.all(
      lessonsQuestions
        .filter(question => answeredIds.has(question.lessonsquestion_id)) // Filter questions
        .map((question) => {
          const scoreKey = `${question.lessonsquestion_id}_score`;
          const positiveKey = `${question.lessonsquestion_id}_positive`;
          const negativeKey = `${question.lessonsquestion_id}_negative`;
          const answerData: LessonsAnswerCreateInput = {
            lessons_answer_score: isFilled(scoreKey) ? data[scoreKey] as number : undefined,
            lessons_answer_positive: isFilled(positiveKey) ? data[positiveKey] as string : undefined,
            lessons_answer_negative: isFilled(negativeKey) ? data[negativeKey] as string : undefined,
          };
          return onAddLessonsAnswers?.(question.lessons_question_category, question.lessonsquestion_id, answerData);
        }),
    ).then(() => {
      setOpenValidate(false);
      onFetchPlayerLessonsAnswers?.();
    });
  };
  const sortCategories = (items: LessonsCategory[]) => items.toSorted(ascendBy('lessons_category_order'));
  const sortQuestions = (items: LessonsQuestion[]) => items.toSorted(ascendBy('lessons_question_order'));
  const sortedCategories = sortCategories(lessonsCategories);

  const initialValues = useMemo<LessonsAnswersValues>(() => Object.assign({}, ...lessonsAnswers.map(n => ({
    [`${n.lessons_answer_question}_score`]: n.lessons_answer_score || 0,
    [`${n.lessons_answer_question}_positive`]: n.lessons_answer_positive || 0,
    [`${n.lessons_answer_question}_negative`]: n.lessons_answer_negative || 0,
  }))), [lessonsAnswers]);

  const methods = useForm<LessonsAnswersValues>({ defaultValues: initialValues });
  const { handleSubmit, reset, subscribe, formState: { isSubmitting } } = methods;

  // The answers arrive after the first render: load them without erasing what the player already typed
  useEffect(() => {
    reset(initialValues, { keepDirtyValues: true });
  }, [initialValues, reset]);

  useEffect(() => subscribe({
    formState: { values: true },
    callback: ({ name }) => {
      if (name?.endsWith('_score')) movedScores.current.add(name);
    },
  }), [subscribe]);

  if (source) {
    return (
      <div className={classes.root}>
        {permissions.isLoggedIn && permissions.canAccess && (
          <Button
            asChild
            priority="secondary"
            style={{
              position: 'absolute',
              top: 20,
              right: 20,
            }}
          >
            <Link to={`/lessons/${source.type}/${source.id}?user=${source.finalUserId}&preview=true`}>
              {t('Switch to preview mode')}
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
                message={t(`No lessons learned categories in this ${source.type} yet.`)}
              />
            </div>
          )}
        </div>
        <FormProvider {...methods}>
          <form id="lessonsAnswersForm" noValidate onSubmit={handleSubmit(submitForm)}>
            {sortedCategories.map((category) => {
              const questions = sortQuestions(lessonsQuestions.filter(n => n.lessons_question_category === category.lessonscategory_id));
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
                              {question.lessons_question_explanation || t('No explanation')}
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
                              {t('Your overall evaluation about this question.')}
                            </Typography>
                            <SliderFieldController
                              disabled={lessonsAnswers.length > 0}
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
                              disabled={lessonsAnswers.length > 0}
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
                              disabled={lessonsAnswers.length > 0}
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
            {sortedCategories.length > 0 && (
              <div style={{
                margin: '50px auto',
                textAlign: 'center',
              }}
              >
                <Button type="button" onClick={() => setOpenValidate(true)} disabled={lessonsAnswers.length > 0 || isSubmitting || source.isUserAbsent}>
                  {t('Submit')}
                </Button>
              </div>
            )}
            <Dialog
              open={openValidate}
              onClose={() => setOpenValidate(false)}
              slots={{ transition: Transition }}
              slotProps={{ paper: { elevation: 1 } }}
            >
              <DialogContent>
                <DialogContentText>
                  {t('Do you want to submit your answers? You will not be able to change them later.')}
                </DialogContentText>
              </DialogContent>
              <DialogActions>
                <Button type="button" priority="secondary" onClick={() => setOpenValidate(false)} disabled={isSubmitting}>
                  {t('Cancel')}
                </Button>
                <Button type="button" onClick={handleSubmit(submitForm)} disabled={isSubmitting}>
                  {t('Submit')}
                </Button>
              </DialogActions>
            </Dialog>
          </form>
        </FormProvider>
      </div>
    );
  }
  return <Loader />;
};

export default LessonsPlayer;
