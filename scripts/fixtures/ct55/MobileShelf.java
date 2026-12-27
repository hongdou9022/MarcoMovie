// Compiled inside the mobile client fixture with the actual cached-tab handlers.
    class Shelf {
        final int TAB_LIBRARY=2;
        final Object shellRoot=new Object();
        int activeTab, librarySubTab, cachedLibrarySubTab, renders;
        long cachedLibraryHistoryRev, renderedHistoryRev, cachedLibraryFavoritesRev;
        Runnable refreshLibraryList;
        // HANDLERS

        void render() {
            bindLibraryList(this::render);
            renders++;
        }

        void test() throws Exception {
            bootstrap();
            a.current.mobileHome=a.mobileShell=this;
            a.root=shellRoot;
            a.current.historyChanged=a.current.favoritesChanged=this::refreshVisibleLibrary;
            render();
            libraryEntered(-1,0);
            require(alarms.isEmpty() && renders==1,"prewarm pulled library");
            peerEpisode();
            activeTab=TAB_LIBRARY;
            libraryEntered(0,activeTab);
            IO.advance(600);
            require(reads==1 && renders==2,"cached entry missed history");
            verifyCard(2,19000,false);
            Runnable manualCompletion = this::refreshVisibleLibrary;
            manualCompletion.run();
            require(renders==2,"completion redrew projected history");
            libraryEntered(activeTab,activeTab);
            require(alarms.isEmpty(),"repeat commit queued IO");

            selectLibrarySubTab(1);render();
            activeTab=0;
            log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
            IO.advance(4000);
            require(reads==2 && renders==3,"off-screen tab redrawn");
            activeTab=TAB_LIBRARY;
            libraryEntered(0,activeTab);
            require(renders==4,"stale cached favorites");
            log.put(change("favorite","show",null));
            IO.advance(4000);
            require(reads==3 && renders==5 && cards(Prefs.FAVORITES).length()==0,"visible favorites stale");
            manualCompletion.run();
            require(renders==5,"completion redrew projected favorites");
            selectLibrarySubTab(2);render();
            require(alarms.isEmpty(),"calendar queued read");
            selectLibrarySubTab(0);render();
            a.root=new Object();
            log.put(change("history","show",null));
            IO.advance(4000);
            require(reads==4 && renders==7 && alarms.isEmpty(),"stale root redrawn");
            System.out.println("mobile warm slot, cached entry, history, favorite, inactive and detached tab PASS");
        }
    }
