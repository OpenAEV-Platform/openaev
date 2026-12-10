import { Chip, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';

import { type MarkingDefinitionOutput } from '../utils/api-types';
import { markingLabel } from '../utils/markings';

interface Props { marking: MarkingDefinitionOutput }

const ItemMarking = ({ marking }: Props) => {
  return (
    <Tooltip key={marking.marking_definition_id}>
      <TooltipTrigger asChild>
        <Chip
          label={markingLabel(marking)}
          color={marking.marking_definition_color}
          style={{ maxWidth: '100%' }}
        />
      </TooltipTrigger>
      <TooltipContent>{markingLabel(marking)}</TooltipContent>
    </Tooltip>
  );
};

export default ItemMarking;
