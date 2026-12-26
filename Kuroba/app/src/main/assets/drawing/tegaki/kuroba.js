// Not a part of Tegaki: connects it to KurobaEx, see WebDrawingController
'use strict';

// Called by the app
window.kurobaExport = function() {
  return Tegaki.bg ? Tegaki.flatten().toDataURL('image/png') : '';
};
window.kurobaIsEmpty = function() {
  return !TegakiHistory.undoStack[0];
};

function kurobaOpen() {
  Tegaki.open({
    width: Math.min(400, Math.max(200, window.innerWidth - 70)),
    height: Math.min(400, Math.max(200, window.innerHeight - 270)),
    onDone: function() {
      Tegaki.resume();
      console.log('kuroba-drawing:attach');
    },
    onCancel: function() { console.log('kuroba-drawing:close'); }
  });
}
kurobaOpen();
