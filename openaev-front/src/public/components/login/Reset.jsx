import { Button, Paper } from '@filigran/design-system';
import { FORM_ERROR } from 'final-form';
import { useCallback, useEffect, useState } from 'react';
import { Form } from 'react-final-form';
import { useDispatch } from 'react-redux';
import { useSearchParams } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import { askReset, resetPassword, validateResetToken } from '../../../actions/Application';
import OldTextField from '../../../components/fields/OldTextField';
import { useFormatter } from '../../../components/i18n';

const useStyles = makeStyles()(() => ({
  container: {
    textAlign: 'center',
    margin: '0 auto',
    width: 400,
  },
}));

const validateFields = (t, values, requiredFields) => {
  const errors = {};
  requiredFields.forEach((field) => {
    if (!values[field]) {
      errors[field] = t('This field is required.');
    }
  });
  return errors;
};

const STEP_ASK_RESET = 'ask';
const STEP_VALIDATE_TOKEN = 'validate';
const STEP_RESET_PASSWORD = 'reset';
const Reset = ({ onCancel }) => {
  const { classes } = useStyles();
  const { t, locale } = useFormatter();
  const dispatch = useDispatch();
  const [searchParams, setSearchParams] = useSearchParams();
  const codeFromLink = searchParams.get('code');
  const [step, setStep] = useState(STEP_ASK_RESET);
  const [token, setToken] = useState();
  const [invalidCode, setInvalidCode] = useState(false);
  // Opens the password form for a code the platform still holds; otherwise back to the first step,
  // whether the code came from the emailed link or was typed in.
  const applyCode = useCallback((code) => {
    const onUnusableCode = () => {
      setInvalidCode(true);
      setStep(STEP_ASK_RESET);
    };
    return dispatch(validateResetToken(code))
      .then((response) => {
        if (response?.data === true) {
          setToken(code);
          setStep(STEP_RESET_PASSWORD);
          // Drop the code from the URL: the reload that follows a successful reset keeps the URL,
          // and the code is spent by then
          setSearchParams((params) => {
            params.delete('code');
            return params;
          }, { replace: true });
        } else {
          onUnusableCode();
        }
      })
      .catch(onUnusableCode);
  }, [dispatch, setSearchParams]);
  // The account activation and password reset emails link here with the code in the query string,
  // so their recipient lands on the password form instead of retyping a 64-character code.
  useEffect(() => {
    if (codeFromLink) {
      applyCode(codeFromLink);
    }
  }, [codeFromLink, applyCode]);
  const onSubmitAskToken = (data) => {
    dispatch(askReset(data.username, locale)).then(() => {
      setStep(STEP_VALIDATE_TOKEN);
    });
  };
  const onSubmitValidateToken = data => applyCode(data.code);
  const onSubmitValidatePassword = data => dispatch(resetPassword(token, data)).then((result) => {
    if (result?.[FORM_ERROR]) {
      // The code may have expired while the form was open: re-check it, back to the first step if so
      applyCode(token);
    }
    return result;
  });
  const onGoToValidateToken = () => setStep(STEP_VALIDATE_TOKEN);
  return (
    <div className={classes.container}>
      <Paper padding={0}>
        <div style={{ padding: 15 }}>
          {invalidCode && (
            <div style={{ marginBottom: 15 }}>
              {t('This code is not valid or has expired. Enter your email address to receive a new one.')}
            </div>
          )}
          {step === STEP_ASK_RESET && (
            <Form
              onSubmit={onSubmitAskToken}
              validate={values => validateFields(t, values, ['username'])}
            >
              {({ handleSubmit, submitting, pristine }) => (
                <form onSubmit={handleSubmit}>
                  <OldTextField
                    name="username"
                    type="text"
                    label={t('Email address')}
                    style={{ marginTop: 5 }}
                  />
                  <div style={{
                    marginTop: 30,
                    display: 'flex',
                    gap: 10,
                    justifyContent: 'center',
                  }}
                  >
                    <Button type="submit" disabled={pristine || submitting}>
                      {t('Send reset code')}
                    </Button>
                    <Button priority="secondary" type="button" onClick={onGoToValidateToken}>
                      {t('I already have a code')}
                    </Button>
                  </div>
                </form>
              )}
            </Form>
          )}
          {step === STEP_VALIDATE_TOKEN && (
            <Form
              onSubmit={onSubmitValidateToken}
              validate={values => validateFields(t, values, ['code'])}
            >
              {({ handleSubmit, submitting, pristine }) => (
                <form onSubmit={handleSubmit}>
                  <OldTextField
                    name="code"
                    type="text"
                    label={t('Enter code')}
                    style={{ marginTop: 5 }}
                  />
                  <Button type="submit" disabled={pristine || submitting} style={{ marginTop: 30 }}>
                    {t('Continue')}
                  </Button>
                </form>
              )}
            </Form>
          )}
          {step === STEP_RESET_PASSWORD && (
            <Form
              onSubmit={onSubmitValidatePassword}
              validate={values => validateFields(t, values, ['password', 'password_validation'])}
            >
              {({ handleSubmit, submitting, pristine }) => (
                <form onSubmit={handleSubmit}>
                  <OldTextField
                    name="password"
                    type="password"
                    label={t('Password')}
                    style={{ marginTop: 5 }}
                  />
                  <OldTextField
                    name="password_validation"
                    type="password"
                    label={t('Password validation')}
                    style={{ marginTop: 5 }}
                  />
                  <Button type="submit" disabled={pristine || submitting} style={{ marginTop: 30 }}>
                    {t('Change your password')}
                  </Button>
                </form>
              )}
            </Form>
          )}
          <div style={{
            marginTop: 10,
            cursor: 'pointer',
          }}
          >
            <a onClick={() => onCancel()}>{t('Back to login')}</a>
          </div>
        </div>
      </Paper>
    </div>
  );
};

export default Reset;
