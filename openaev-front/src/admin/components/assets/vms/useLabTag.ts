import { useEffect, useRef } from 'react';

import { type UserHelper } from '../../../../actions/helper';
import { fetchTags } from '../../../../actions/tags/tag-action';
import { type TagHelper } from '../../../../actions/tags/tag-helper';
import { useHelper } from '../../../../store';
import { simplePostCall } from '../../../../utils/Action';
import { type Tag, type TagCreateInput } from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';

export const LAB_TAG = 'lab';
// The green of the disposable lab mockups.
const LAB_TAG_COLOR = '#4caf50';

// The `lab` tag every lab VM carries. It is created on first use (the upsert returns the existing one
// otherwise), then loaded in the store so the tag field can show it. Undefined until it is known.
const useLabTag = (): string | undefined => {
  const dispatch = useAppDispatch();
  const { tags }: { tags: Tag[] } = useHelper((helper: TagHelper & UserHelper) => ({ tags: helper.getTags() }));
  const tagId = tags.find(tag => tag.tag_name === LAB_TAG)?.tag_id;
  const requested = useRef(false);

  useEffect(() => {
    if (tagId || requested.current) return;
    requested.current = true;
    const input: TagCreateInput = {
      tag_name: LAB_TAG,
      tag_color: LAB_TAG_COLOR,
    };
    simplePostCall('/api/tags/upsert', input)
      .then(() => dispatch(fetchTags()))
      .catch(() => {
        // The error is already shown: the install stays unavailable without the tag.
      });
  }, [tagId, dispatch]);

  return tagId;
};

export default useLabTag;
