import { describe, expect, it } from 'vitest';

import BASE_ENTITIES from '../../../../../../../admin/components/workspaces/custom_dashboards/widgets/configuration/BaseEntities';
import de from '../../../../../../../utils/lang/de.json';
import en from '../../../../../../../utils/lang/en.json';
import es from '../../../../../../../utils/lang/es.json';
import fr from '../../../../../../../utils/lang/fr.json';
import it_ from '../../../../../../../utils/lang/it.json';
import ja from '../../../../../../../utils/lang/ja.json';
import ko from '../../../../../../../utils/lang/ko.json';
import ru from '../../../../../../../utils/lang/ru.json';
import zh from '../../../../../../../utils/lang/zh.json';

const catalogs: [string, Record<string, string>][] = [
  ['en', en], ['de', de], ['es', es], ['fr', fr], ['it', it_], ['ja', ja], ['ko', ko], ['ru', ru], ['zh', zh],
];

// The trend tooltip of a Number widget (WidgetTitle) translates `${base_entity}-singular` / `-plural`.
describe('Number widget trend wording of each base entity', () => {
  describe.each(catalogs)('in %s', (_lang, catalog) => {
    it('given_eachBaseEntity_should_haveSingularAndPluralKeys', () => {
      // Arrange
      const keys = BASE_ENTITIES.flatMap(entity => [`${entity}-singular`, `${entity}-plural`]);

      // Act
      const missing = keys.filter(key => catalog[key] === undefined);

      // Assert
      expect(missing).toEqual([]);
    });
  });
});
