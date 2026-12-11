package io.openaev.api.lessons;

import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.LessonsQuestion;
import io.openaev.rest.lessons.form.LessonsCategoryUpdateInput;
import io.openaev.rest.lessons.form.LessonsQuestionCreateInput;

public final class LessonsMapper {

  private LessonsMapper() {}

  public static void copyInput(LessonsCategoryUpdateInput input, LessonsCategory category) {
    category.setName(input.getName());
    category.setDescription(input.getDescription());
    category.setOrder(input.getOrder());
  }

  public static LessonsQuestion toQuestion(LessonsQuestionCreateInput input) {
    LessonsQuestion question = new LessonsQuestion();
    question.setContent(input.getContent());
    question.setExplanation(input.getExplanation());
    question.setOrder(input.getOrder());
    return question;
  }
}
