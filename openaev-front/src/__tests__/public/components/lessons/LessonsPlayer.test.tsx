import '@testing-library/jest-dom/vitest';

import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { type ReactNode } from 'react';
import { IntlProvider } from 'react-intl';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { ViewLessonContext, type ViewLessonContextType } from '../../../../admin/components/common/Context';
import LessonsPlayer from '../../../../public/components/lessons/LessonsPlayer';
import LessonsPreview from '../../../../public/components/lessons/LessonsPreview';
import { type LessonsAnswer, type LessonsCategory, type LessonsQuestion } from '../../../../utils/api-types';

afterEach(cleanup);

const theme = createTheme();
const SOURCE = {
  id: 'sim-1',
  type: 'simulation',
  name: 'Simulation',
  subtitle: 'Subtitle',
  finalUserId: 'user-1',
};
const PERMISSIONS = {
  isLoggedIn: false,
  canAccess: false,
};

const category = {
  lessonscategory_id: 'cat-1',
  lessons_category_name: 'Category',
  lessons_category_order: 1,
} as LessonsCategory;
const question = (id: string, order: number) => ({
  lessonsquestion_id: id,
  lessons_question_category: 'cat-1',
  lessons_question_content: `Question ${id}`,
  lessons_question_order: order,
}) as LessonsQuestion;
const QUESTIONS = [question('q-1', 1), question('q-2', 2)];

const Wrapper = ({ children, context }: {
  children: ReactNode;
  context?: ViewLessonContextType;
}) => (
  <IntlProvider locale="en" messages={{}}>
    <ThemeProvider theme={theme}>
      <MemoryRouter>
        <ViewLessonContext.Provider value={context ?? {}}>{children}</ViewLessonContext.Provider>
      </MemoryRouter>
    </ThemeProvider>
  </IntlProvider>
);

const renderPlayer = (answers: LessonsAnswer[] = []) => {
  const onAddLessonsAnswers = vi.fn().mockResolvedValue({});
  const onFetchPlayerLessonsAnswers = vi.fn().mockResolvedValue([]);
  render(
    <Wrapper context={{
      onAddLessonsAnswers,
      onFetchPlayerLessonsAnswers,
    }}
    >
      <LessonsPlayer
        source={SOURCE}
        lessonsCategories={[category]}
        lessonsQuestions={QUESTIONS}
        lessonsAnswers={answers}
        permissions={PERMISSIONS}
      />
    </Wrapper>,
  );
  return {
    onAddLessonsAnswers,
    onFetchPlayerLessonsAnswers,
  };
};

const submit = async () => {
  fireEvent.click(screen.getAllByRole('button', { name: 'Submit' })[0]);
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Submit' }));
};

describe('LessonsPlayer', () => {
  it('given_untouched_form_should_send_no_answer', async () => {
    // Arrange
    const { onAddLessonsAnswers, onFetchPlayerLessonsAnswers } = renderPlayer();
    // Act
    await submit();
    // Assert
    await waitFor(() => expect(onFetchPlayerLessonsAnswers).toHaveBeenCalled());
    expect(onAddLessonsAnswers).not.toHaveBeenCalled();
  });

  it('given_moved_slider_should_send_only_the_score_of_that_question', async () => {
    // Arrange
    const { onAddLessonsAnswers } = renderPlayer();
    const [firstSlider] = screen.getAllByRole('slider', { name: 'Global evaluation' });
    // Act
    fireEvent.keyDown(firstSlider, { key: 'ArrowRight' });
    await submit();
    // Assert
    await waitFor(() => expect(onAddLessonsAnswers).toHaveBeenCalledTimes(1));
    expect(onAddLessonsAnswers).toHaveBeenCalledWith('cat-1', 'q-1', {
      lessons_answer_score: 10,
      lessons_answer_positive: undefined,
      lessons_answer_negative: undefined,
    });
  });

  it('given_comment_only_should_send_the_comment_without_score', async () => {
    // Arrange
    const { onAddLessonsAnswers } = renderPlayer();
    const [positive] = screen.getAllByRole('textbox');
    // Act
    fireEvent.change(positive, { target: { value: 'Good' } });
    await submit();
    // Assert
    await waitFor(() => expect(onAddLessonsAnswers).toHaveBeenCalledTimes(1));
    expect(onAddLessonsAnswers).toHaveBeenCalledWith('cat-1', 'q-1', {
      lessons_answer_score: undefined,
      lessons_answer_positive: 'Good',
      lessons_answer_negative: undefined,
    });
  });

  it('given_slider_moved_back_to_zero_should_still_send_score_zero', async () => {
    // Arrange
    const { onAddLessonsAnswers } = renderPlayer();
    const [firstSlider] = screen.getAllByRole('slider', { name: 'Global evaluation' });
    // Act
    fireEvent.keyDown(firstSlider, { key: 'ArrowRight' });
    fireEvent.keyDown(firstSlider, { key: 'ArrowLeft' });
    await submit();
    // Assert
    await waitFor(() => expect(onAddLessonsAnswers).toHaveBeenCalledTimes(1));
    expect(onAddLessonsAnswers.mock.calls[0][2].lessons_answer_score).toBe(0);
  });

  it('given_existing_answers_should_show_them_and_lock_the_form', () => {
    // Arrange / Act
    renderPlayer([{
      lessons_answer_question: 'q-1',
      lessons_answer_score: 40,
      lessons_answer_positive: 'Fine',
    } as LessonsAnswer]);
    // Assert
    expect(screen.getAllByRole('slider', { name: 'Global evaluation' })[0]).toHaveAttribute('aria-valuenow', '40');
    expect(screen.getAllByRole('textbox')[0]).toHaveValue('Fine');
    expect(screen.getAllByRole('button', { name: 'Submit' })[0]).toBeDisabled();
  });
});

describe('LessonsPreview', () => {
  it('given_preview_should_render_every_question_with_a_disabled_submit', () => {
    // Arrange / Act
    render(
      <Wrapper>
        <LessonsPreview source={SOURCE} lessonsCategories={[category]} lessonsQuestions={QUESTIONS} permissions={PERMISSIONS} />
      </Wrapper>,
    );
    // Assert
    expect(screen.getAllByRole('slider', { name: 'Global evaluation' })).toHaveLength(2);
    expect(screen.getByRole('button', { name: 'Submit' })).toBeDisabled();
  });
});
