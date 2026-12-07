import { buildFindingTypeRows } from '../../../../components/common/facets/ContractFacets';
import { type FacetSection, FacetSidebar } from '../../../../components/common/facets/FacetFilters';
import useFacetFilterToggle from '../../../../components/common/facets/useFacetFilterToggle';
import type { FilterHelpers } from '../../../../components/common/queryable/filter/FilterHelpers';
import { useFormatter } from '../../../../components/i18n';
import type { SearchPaginationInput } from '../../../../utils/api-types';
import useFindingFacetCounts from '../useFindingFacetCounts';

interface Props {
  searchPaginationInput: SearchPaginationInput;
  filterHelpers: FilterHelpers;
}

const TYPE_FILTER_KEY = 'finding_type';

const FindingSidebar = ({ searchPaginationInput, filterHelpers }: Props) => {
  const { t } = useFormatter();
  const { valuesOf, toggle } = useFacetFilterToggle(searchPaginationInput, filterHelpers);
  const facetCounts = useFindingFacetCounts(searchPaginationInput);

  const sections: FacetSection[] = [{
    id: 'type',
    label: t('Type'),
    rows: buildFindingTypeRows({
      t,
      statusValues: valuesOf(TYPE_FILTER_KEY),
      statusCounts: facetCounts?.types,
      toggle: value => toggle(TYPE_FILTER_KEY, value),
    }),
  }];

  return <FacetSidebar sections={sections} />;
};

export default FindingSidebar;
